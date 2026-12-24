import { spawn, type ChildProcess } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
import type { AppConfig } from './config';
import { ConfigStore } from './config';
import { runProbe, type ProbeResult } from './health';
import { evidencePath, safeAppendFile, safeWriteFile } from './logging';

export type RuntimeState = 'STARTING' | 'UP' | 'NOT_READY' | 'DOWN' | 'STOPPING';

export interface RuntimeStatus {
  state: RuntimeState;
  /** 后端进程是否由本应用拉起 */
  managedByApp: boolean;
  pid: number | null;
  checkedAt: string | null;
  /** /health：进程存活探测 */
  health: ProbeResult | null;
  /** /ready：业务就绪探测，/health 失败时跳过 */
  ready: ProbeResult | null;
  message: string;
}

/**
 * 后端进程与状态监管：
 * - 先 /health 判断进程存活，再 /ready 判断业务就绪，结果推送给渲染进程；
 * - 可由桌面端按本地环境变量文件拉起/停止后端，不改后端代码。
 */
export class BackendSupervisor {
  private child: ChildProcess | null = null;
  private timer: NodeJS.Timeout | null = null;
  private refreshing = false;
  private startupDeadline = 0;
  private status: RuntimeStatus = {
    state: 'DOWN',
    managedByApp: false,
    pid: null,
    checkedAt: null,
    health: null,
    ready: null,
    message: '尚未检查后端状态'
  };

  private runLogFile: string | null = null;
  private pidFile: string | null = null;

  constructor(
    private readonly store: ConfigStore,
    private readonly appRoot: string,
    /** 日志与证据目录；null 表示没有可用目录，此时所有证据写入静默跳过 */
    private readonly evidenceDir: string | null,
    private readonly onStatus: (status: RuntimeStatus) => void,
    private readonly log: (message: string) => void,
    options?: { pidFile?: string }
  ) {
    this.pidFile = options?.pidFile ?? null;
  }

  getStatus(): RuntimeStatus {
    return this.status;
  }

  start(): void {
    const config = this.store.get();
    this.log(`存活探测 ${config.healthPath}，就绪探测 ${config.readyPath}，API Base URL ${config.apiBaseUrl}`);
    void this.refreshThenSchedule();
  }

  async refreshNow(): Promise<RuntimeStatus> {
    await this.refresh();
    return this.status;
  }

  async startBackend(): Promise<RuntimeStatus> {
    if (this.child) {
      return this.status;
    }

    const config = this.store.get();
    const envFile = this.store.resolveEnvFile(config);
    if (!existsSync(envFile)) {
      this.updateStatus({
        ...this.status,
        managedByApp: false,
        pid: null,
        message: `未找到本地启动环境变量文件 ${config.backend.envFile}，请按页面指引手动启动后端`
      });
      return this.status;
    }

    const env = this.readLocalEnv(envFile);
    const cwd = this.store.resolveBackendCwd(config);
    this.log(`启动后端：${config.backend.command} ${config.backend.args.join(' ')}（cwd=${cwd}）`);

    const runLog = evidencePath(this.evidenceDir, `backend-run-${stamp()}.log`);
    this.runLogFile = runLog;
    const child = spawn(config.backend.command, config.backend.args, {
      cwd,
      env: { ...process.env, ...env },
      shell: true,
      windowsHide: true,
      detached: process.platform !== 'win32'
    });

    this.child = child;
    this.startupDeadline = Date.now() + config.backend.startupTimeoutMs;
    writePidFile(this.pidFile, child.pid ?? null);

    // 证据写入失败只记录错误，不能影响后端监管
    const writeRunLog = (text: string): void =>
      safeAppendFile(runLog, text, (message) => this.log(message));
    child.stdout?.on('data', (chunk: Buffer) => writeRunLog(chunk.toString()));
    child.stderr?.on('data', (chunk: Buffer) => writeRunLog(chunk.toString()));

    child.on('error', (error) => {
      this.log(`后端进程启动失败：${error.message}`);
      writeRunLog(`\n[spawn error] ${error.message}\n`);
      this.child = null;
      clearPidFile(this.pidFile);
      this.updateStatus({
        ...this.status,
        managedByApp: false,
        pid: null,
        state: 'DOWN',
        message: `后端进程启动失败：${error.message}（请确认已安装 Java 21 并检查后端配置）`
      });
      void this.refreshThenSchedule();
    });

    child.on('exit', (code, signal) => {
      this.log(`后端进程退出：code=${code ?? 'null'} signal=${signal ?? 'null'}`);
      writeRunLog(`\n[exit] code=${code ?? 'null'} signal=${signal ?? 'null'}\n`);
      if (this.child === child) {
        this.child = null;
      }
      clearPidFile(this.pidFile);
      const tail = runLog ? readLogTail(runLog) : null;
      this.updateStatus({
        ...this.status,
        managedByApp: false,
        pid: null,
        state: 'DOWN',
        message: `后端进程已退出（code=${code ?? 'null'}）${tail ? `：${tail}` : ''}`
      });
      void this.refreshThenSchedule();
    });

    this.updateStatus({
      ...this.status,
      state: 'STARTING',
      managedByApp: true,
      pid: child.pid ?? null,
      message: '后端进程启动中，等待存活与就绪检查'
    });
    void this.refreshThenSchedule();
    return this.status;
  }

  async stopBackend(): Promise<RuntimeStatus> {
    if (!this.child) {
      return this.status;
    }
    const pid = this.child.pid;
    this.updateStatus({
      ...this.status,
      state: 'STOPPING',
      message: '正在停止后端进程'
    });
    this.log(`停止后端进程：pid=${pid ?? 'unknown'}`);
    if (pid) {
      terminateProcessTree(pid, this.log);
    } else {
      this.child.kill();
    }
    // 终止流程结束后才清理 PID 文件，避免外部停止脚本失去依据
    clearPidFile(this.pidFile);
    return this.status;
  }

  /** 应用退出时清理由本应用拉起的后端进程 */
  shutdown(): void {
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    const child = this.child;
    this.child = null;
    const pid = child?.pid;
    if (pid) {
      // 同步终止（最多 5 秒），确保退出流程在 kill 落地后才继续；
      // 仍在运行的子进程视为本实例所有，否则回退到命令行校验
      terminateProcessTree(pid, this.log, { trusted: child?.exitCode === null });
    }
    // PID 文件必须在终止流程完成后再清理
    clearPidFile(this.pidFile);
  }

  private async refreshThenSchedule(): Promise<void> {
    await this.refresh();
    this.scheduleNext();
  }

  private scheduleNext(): void {
    if (this.timer) {
      clearTimeout(this.timer);
    }
    const interval = this.status.state === 'STARTING' ? 1000 : this.store.get().healthRefreshMs;
    this.timer = setTimeout(() => void this.refreshThenSchedule(), interval);
  }

  private async refresh(): Promise<void> {
    if (this.refreshing) {
      return;
    }
    this.refreshing = true;
    try {
      const config = this.store.get();
      // 顺序固定：先存活，再就绪；存活失败时不再请求就绪端点
      const health = await runProbe(config, config.healthPath);
      const ready = health.ok ? await runProbe(config, config.readyPath) : null;
      const state = this.resolveState(health, ready);
      const message = this.describeState(state, health, ready);
      this.updateStatus({
        state,
        managedByApp: this.child !== null,
        pid: this.child?.pid ?? null,
        checkedAt: health.checkedAt,
        health,
        ready,
        message
      });
      this.persistProbes(config, health, ready);
    } catch (error) {
      this.log(`后端探测异常：${error instanceof Error ? error.message : String(error)}`);
    } finally {
      this.refreshing = false;
    }
  }

  private resolveState(health: ProbeResult, ready: ProbeResult | null): RuntimeState {
    if (this.child && !health.ok) {
      return Date.now() > this.startupDeadline ? 'DOWN' : 'STARTING';
    }
    if (!health.ok) {
      return 'DOWN';
    }
    return ready?.ok ? 'UP' : 'NOT_READY';
  }

  private describeState(
    state: RuntimeState,
    health: ProbeResult,
    ready: ProbeResult | null
  ): string {
    if (state === 'UP') {
      return this.child ? '后端已就绪（本应用启动）' : '后端已就绪（外部启动）';
    }
    if (state === 'NOT_READY') {
      const reason = ready?.failure?.message ?? '就绪探测未通过';
      const detail = ready?.detail ? `（${ready.detail}）` : '';
      return `后端存活但未就绪：${reason}${detail}`;
    }
    if (state === 'STARTING') {
      return '后端进程启动中，等待存活与就绪检查';
    }
    if (this.child) {
      const tail = this.runLogFile ? readLogTail(this.runLogFile) : null;
      return `启动超时仍未通过存活检查${tail ? `：${tail}` : '，请查看日志目录下的后端运行日志'}`;
    }
    if (health.failure) {
      return `后端未启动或不可达：${health.failure.message}`;
    }
    return '后端未启动';
  }

  private updateStatus(next: RuntimeStatus): void {
    const prev = this.status;
    this.status = next;
    if (prev.state !== next.state || prev.message !== next.message) {
      safeAppendFile(
        evidencePath(this.evidenceDir, 'runtime.log'),
        `[${new Date().toISOString()}] ${prev.state} -> ${next.state} | ${next.message}\n`,
        (message) => this.log(message)
      );
    }
    this.onStatus(next);
  }

  private persistProbes(
    config: AppConfig,
    health: ProbeResult,
    ready: ProbeResult | null
  ): void {
    const record = {
      checkedAt: health.checkedAt,
      config: {
        apiBaseUrl: config.apiBaseUrl,
        healthPath: config.healthPath,
        readyPath: config.readyPath
      },
      health,
      ready
    };
    safeAppendFile(
      evidencePath(this.evidenceDir, 'probe-history.jsonl'),
      `${JSON.stringify(record)}\n`,
      (message) => this.log(message)
    );
    safeWriteFile(
      evidencePath(this.evidenceDir, 'probe-latest.json'),
      `${JSON.stringify(record, null, 2)}\n`,
      (message) => this.log(message)
    );
  }

  private readLocalEnv(file: string): Record<string, string> {
    try {
      const parsed = JSON.parse(readFileSync(file, 'utf-8')) as Record<string, unknown>;
      const env: Record<string, string> = {};
      for (const [key, value] of Object.entries(parsed)) {
        if (typeof value === 'string' || typeof value === 'number') {
          env[key] = String(value);
        }
      }
      return env;
    } catch (error) {
      this.log(`读取本地环境变量文件失败：${error instanceof Error ? error.message : String(error)}`);
      return {};
    }
  }
}

function stamp(): string {
  return new Date().toISOString().replace(/[:.]/g, '-');
}


/** 日志尾部摘要：只取最后一行并截断，避免把完整日志或潜在敏感内容塞进状态栏 */
export function readLogTail(file: string, maxLength = 180): string | null {
  try {
    const text = readFileSync(file, 'utf-8');
    const lines = text.split(/\r?\n/).map((line) => line.trim()).filter((line) => line.length > 0);
    if (lines.length === 0) {
      return null;
    }
    const last = lines[lines.length - 1];
    return last.length > maxLength ? `${last.slice(0, maxLength)}…` : last;
  } catch {
    return null;
  }
}

/** 结束后端进程树：Windows 使用同步 taskkill /T，类 Unix 杀独立进程组 */
export function terminateProcessTree(
  pid: number,
  log?: (message: string) => void,
  options?: { trusted?: boolean }
): boolean {
  if (!Number.isInteger(pid) || pid <= 0) {
    return false;
  }
  const warn = (message: string): void => log?.(message);
  try {
    if (process.platform === 'win32') {
      // trusted 表示 pid 是本实例刚拉起、仍在运行的子进程；
      // 其余情况先确认命令行带后端标识，避免 PID 被复用时误杀无关 Java 进程
      if (options?.trusted !== true && !isOurBackendProcess(pid)) {
        warn(`pid=${pid} 不是本应用启动的后端进程（可能已退出），跳过结束`);
        return false;
      }
      // 同步执行并限时 5 秒：退出流程必须等 kill 落地，且不能无限阻塞
      const result = spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], {
        encoding: 'utf-8',
        windowsHide: true,
        timeout: 5000
      });
      if (result.error) {
        warn(`结束后端进程 pid=${pid} 失败：${result.error.message}`);
        return false;
      }
      if (result.status !== 0) {
        const detail = (result.stderr ?? '').trim();
        warn(`结束后端进程 pid=${pid} 返回 ${result.status}${detail ? `：${detail}` : ''}`);
        return false;
      }
      return true;
    }
    try {
      process.kill(-pid, 'SIGTERM');
    } catch {
      process.kill(pid, 'SIGTERM');
    }
    const timer = setTimeout(() => {
      try {
        process.kill(-pid, 'SIGKILL');
      } catch {
        try {
          process.kill(pid, 'SIGKILL');
        } catch {
          // 进程已退出
        }
      }
    }, 1500);
    timer.unref?.();
    return true;
  } catch (error) {
    warn(`结束后端进程 pid=${pid} 异常：${error instanceof Error ? error.message : String(error)}`);
    return false;
  }
}

export function writePidFile(file: string | null, pid: number | null): void {
  if (!file || !pid) {
    return;
  }
  try {
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, `${JSON.stringify({ pid, startedAt: new Date().toISOString(), marker: 'musicbridge-backend' })}\n`, 'utf-8');
  } catch {
    // 非关键路径
  }
}

export function clearPidFile(file: string | null): void {
  if (!file) {
    return;
  }
  try {
    if (existsSync(file)) {
      unlinkSync(file);
    }
  } catch {
    // 忽略清理失败
  }
}

/**
 * 启动时清理上次异常退出残留的后端进程。
 * 只在 PID 文件中的进程命令行包含 musicbridge-backend 标识时结束它，避免误杀被复用的无关 PID。
 */
export function cleanupStaleBackend(pidFile: string, log: (message: string) => void): void {
  if (!existsSync(pidFile)) {
    return;
  }
  try {
    const parsed = JSON.parse(readFileSync(pidFile, 'utf-8')) as { pid?: unknown; marker?: unknown };
    const pid = typeof parsed.pid === 'number' ? parsed.pid : null;
    if (!pid || !isOurBackendProcess(pid)) {
      clearPidFile(pidFile);
      return;
    }
    log(`发现上次残留的后端进程 pid=${pid}，正在清理`);
    terminateProcessTree(pid);
    clearPidFile(pidFile);
  } catch {
    clearPidFile(pidFile);
  }
}

export function isOurBackendProcess(pid: number): boolean {
  try {
    if (process.platform === 'linux') {
      const cmdline = readFileSync(`/proc/${pid}/cmdline`, 'utf-8').replace(/\0/g, ' ');
      return matchesBackendCommandLine(cmdline);
    }
    if (process.platform === 'win32') {
      const result = spawnSync('powershell', ['-NoProfile', '-Command',
        `(Get-CimInstance Win32_Process -Filter 'ProcessId=${pid}').CommandLine`],
        { encoding: 'utf-8', windowsHide: true, timeout: 5000 });
      return matchesBackendCommandLine(result.stdout ?? '');
    }
    const result = spawnSync('ps', ['-p', String(pid), '-o', 'command='], { encoding: 'utf-8' });
    return matchesBackendCommandLine(result.stdout ?? '');
  } catch {
    return false;
  }
}

/**
 * 命令行是否属于本应用的后端进程。
 * 只认 musicbridge-backend 标识，PID 被复用时避免误杀其他 Java 进程。
 */
export function matchesBackendCommandLine(commandLine: string): boolean {
  return commandLine.toLowerCase().includes('musicbridge-backend');
}
