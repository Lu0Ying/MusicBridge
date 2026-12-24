import { spawn, spawnSync, type ChildProcess } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import { basename, dirname, isAbsolute, join, resolve } from 'node:path';
import type { AppConfig, BackendLaunchConfig } from './config';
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

const INSTANCE_MARKER_PROPERTY = '-Dmusicbridge.managed.instance=';

export interface BackendSpawnPlan {
  command: string;
  args: string[];
  shell: boolean;
  /** 后端必须脱离 Electron 生命周期：Windows 下非 detached 子进程会被 libuv kill-on-close Job 连带结束 */
  detached: boolean;
  /** 仅直接拉起 Java 时注入；用于严格确认孤儿进程属于当前实例 */
  instanceToken: string | null;
}

/**
 * 组装后端启动参数。
 * Windows 下只有批处理（.cmd/.bat）需要 shell；java 直接 spawn，
 * 避免 child.pid 指向 cmd.exe 而不是实际 Java 进程。
 */
export function buildBackendSpawnPlan(
  launch: Pick<BackendLaunchConfig, 'command' | 'args'>,
  platform: NodeJS.Platform = process.platform,
  token: string = randomUUID()
): BackendSpawnPlan {
  const base = basename(launch.command).toLowerCase();
  const needsShell = platform === 'win32' && (base.endsWith('.cmd') || base.endsWith('.bat'));
  if (needsShell) {
    return { command: launch.command, args: [...launch.args], shell: true, detached: true, instanceToken: null };
  }
  const isJava = base === 'java' || base === 'java.exe' || base === 'javaw' || base === 'javaw.exe';
  if (!isJava) {
    return { command: launch.command, args: [...launch.args], shell: false, detached: true, instanceToken: null };
  }
  const marker = `${INSTANCE_MARKER_PROPERTY}${token}`;
  return {
    command: launch.command,
    args: [marker, ...launch.args],
    shell: false,
    detached: true,
    instanceToken: token
  };
}

/**
 * 解析真实 Java 可执行文件路径。
 * Windows 下 PATH 里的 java 可能是 Oracle javapath 启动器（会再派生真正的 java.exe 子进程），
 * 直接 spawn 会导致 PID 文件记录启动器而不是实际 JVM；这里通过 java.home 定位真实 java。
 */
export function resolveJavaExecutable(
  command: string,
  platform: NodeJS.Platform = process.platform
): string {
  const base = basename(command).toLowerCase();
  const isJava = base === 'java' || base === 'java.exe' || base === 'javaw' || base === 'javaw.exe';
  if (!isJava) {
    return command;
  }
  const cacheKey = `${platform}|${command}`;
  const cached = javaExecutableCache.get(cacheKey);
  if (cached) {
    return cached;
  }
  const result = spawnSync(command, ['-XshowSettings:properties', '-version'], {
    encoding: 'utf-8',
    windowsHide: true,
    timeout: 10000
  });
  const output = `${result.stdout ?? ''}\n${result.stderr ?? ''}`;
  const home = parseJavaHome(output);
  if (home) {
    const exe = join(home, 'bin', platform === 'win32' ? 'java.exe' : 'java');
    if (existsSync(exe)) {
      javaExecutableCache.set(cacheKey, exe);
      return exe;
    }
  }
  return command;
}

const javaExecutableCache = new Map<string, string>();

export function parseJavaHome(output: string): string | null {
  const match = output.match(/^\s*java\.home\s*=\s*(.+?)\s*$/m);
  return match && match[1] ? match[1] : null;
}

/** 把 -jar 后的相对路径解析成绝对路径，便于按安装目录严格识别当前实例的后端 */
export function resolveJarArgument(args: string[], cwd: string): string[] {
  const index = args.indexOf('-jar');
  if (index < 0 || index + 1 >= args.length) {
    return [...args];
  }
  const raw = args[index + 1];
  if (!raw || isAbsolute(raw)) {
    return [...args];
  }
  const next = [...args];
  next[index + 1] = resolve(cwd, raw);
  return next;
}

/**
 * 后端进程与状态监管：
 * - 先 /health 判断进程存活，再 /ready 判断业务就绪，结果推送给渲染进程；
 * - 可由桌面端按本地环境变量文件拉起/停止后端，不改后端代码。
 */
export class BackendSupervisor {
  private child: ChildProcess | null = null;
  private childToken: string | null = null;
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
    const plan = buildBackendSpawnPlan({
      command: resolveJavaExecutable(config.backend.command),
      args: resolveJarArgument(config.backend.args, cwd)
    });
    this.log(`启动后端：${plan.command} ${plan.args.join(' ')}（cwd=${cwd}）`);

    const runLog = evidencePath(this.evidenceDir, `backend-run-${stamp()}.log`);
    this.runLogFile = runLog;
    const child = spawn(plan.command, plan.args, {
      cwd,
      env: { ...process.env, ...env },
      shell: plan.shell,
      windowsHide: true,
      detached: plan.detached
    });

    this.child = child;
    this.childToken = plan.instanceToken;
    this.startupDeadline = Date.now() + config.backend.startupTimeoutMs;
    writePidFile(this.pidFile, child.pid ?? null, {
      instanceToken: plan.instanceToken,
      shell: plan.shell,
      command: plan.command
    });

    // 证据写入失败只记录错误，不能影响后端监管
    const writeRunLog = (text: string): void =>
      safeAppendFile(runLog, text, (message) => this.log(message));
    child.stdout?.on('data', (chunk: Buffer) => writeRunLog(chunk.toString()));
    child.stderr?.on('data', (chunk: Buffer) => writeRunLog(chunk.toString()));

    child.on('error', (error) => {
      this.log(`后端进程启动失败：${error.message}`);
      writeRunLog(`\n[spawn error] ${error.message}\n`);
      this.child = null;
      this.childToken = null;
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
        this.childToken = null;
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
      terminateProcessTree(pid, this.log, {
        trusted: this.child.exitCode === null,
        instanceToken: this.childToken
      });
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
    const token = this.childToken;
    this.childToken = null;
    const pid = child?.pid;
    if (pid) {
      // 同步终止（最多 5 秒），确保退出流程在 kill 落地后才继续；
      // 仍在运行的子进程视为本实例所有，否则回退到实例令牌校验
      terminateProcessTree(pid, this.log, { trusted: child?.exitCode === null, instanceToken: token });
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
  options?: { trusted?: boolean; instanceToken?: string | null }
): boolean {
  if (!Number.isInteger(pid) || pid <= 0) {
    return false;
  }
  const warn = (message: string): void => log?.(message);
  try {
    // trusted 表示 pid 是本实例刚拉起、仍在运行的子进程；
    // 其余情况先确认命令行属于当前实例，避免 PID 被复用时误杀无关进程或其他实例
    if (options?.trusted !== true && !isOurBackendProcess(pid, options?.instanceToken)) {
      warn(`pid=${pid} 不是当前 MusicBridge 实例的后端进程（可能已退出），跳过结束`);
      return false;
    }
    if (process.platform === 'win32') {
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

export interface PidFileOptions {
  instanceToken?: string | null;
  shell?: boolean;
  command?: string;
}

export function writePidFile(
  file: string | null,
  pid: number | null,
  options?: PidFileOptions
): void {
  if (!file || !pid) {
    return;
  }
  try {
    mkdirSync(dirname(file), { recursive: true });
    const record: Record<string, unknown> = {
      pid,
      startedAt: new Date().toISOString(),
      marker: 'musicbridge-backend'
    };
    if (options?.instanceToken) {
      record.instanceToken = options.instanceToken;
    }
    if (typeof options?.shell === 'boolean') {
      record.shell = options.shell;
    }
    if (options?.command) {
      record.command = options.command;
    }
    writeFileSync(file, `${JSON.stringify(record)}\n`, 'utf-8');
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
 * PID 文件记录的是实际 Java 进程 PID 与本次启动注入的实例令牌；
 * 只有命令行同时匹配后端标识和实例令牌时才结束，无法确认时保留现场不扩大查杀范围。
 */
export function cleanupStaleBackend(pidFile: string, log: (message: string) => void): void {
  if (!existsSync(pidFile)) {
    return;
  }
  let parsed: { pid?: unknown; instanceToken?: unknown };
  try {
    parsed = JSON.parse(readFileSync(pidFile, 'utf-8')) as { pid?: unknown; instanceToken?: unknown };
  } catch {
    clearPidFile(pidFile);
    return;
  }
  const pid = typeof parsed.pid === 'number' && Number.isInteger(parsed.pid) && parsed.pid > 0
    ? parsed.pid
    : null;
  if (!pid) {
    clearPidFile(pidFile);
    return;
  }
  const instanceToken = typeof parsed.instanceToken === 'string' && parsed.instanceToken.length > 0
    ? parsed.instanceToken
    : null;
  const query = queryProcessCommandLine(pid);
  if (!query.ok) {
    log(`无法查询 PID 文件中的后端进程 pid=${pid} 命令行，保留 PID 文件与进程现场`);
    return;
  }
  if (query.commandLine === null) {
    // 记录进程已退出时，仍按本次实例令牌精确定位可能存活的孤儿后端（如启动器退出但 JVM 仍在）
    const orphans = instanceToken ? findBackendProcessIdsByToken(instanceToken) : [];
    if (orphans.length > 0) {
      log(`PID 文件记录的后端进程 pid=${pid} 已不存在，发现同一实例令牌的残留后端 pid=${orphans.join(',')}，正在清理`);
      let allTerminated = true;
      for (const orphanPid of orphans) {
        if (!terminateProcessTree(orphanPid, log, { instanceToken })) {
          allTerminated = false;
        }
      }
      if (allTerminated) {
        clearPidFile(pidFile);
        log(`已清理残留后端进程 pid=${orphans.join(',')}`);
      } else {
        log('清理残留后端进程未成功，保留 PID 文件以便排查');
      }
      return;
    }
    log(`PID 文件记录的后端进程 pid=${pid} 已不存在，清理过期 PID 文件`);
    clearPidFile(pidFile);
    return;
  }
  if (!matchesBackendCommandLine(query.commandLine, instanceToken)) {
    log(`pid=${pid} 不是当前 MusicBridge 实例的后端进程，跳过清理并保留 PID 文件`);
    return;
  }
  log(`发现上次残留的后端进程 pid=${pid}，正在清理`);
  const terminated = terminateProcessTree(pid, log, { instanceToken });
  if (terminated) {
    clearPidFile(pidFile);
    log(`已清理残留后端进程 pid=${pid}`);
  } else {
    log(`清理残留后端进程 pid=${pid} 未成功，保留 PID 文件以便排查`);
  }
}

export interface ProcessCommandLineQuery {
  /** 查询本身是否成功；false 表示无法确认进程状态 */
  ok: boolean;
  /** null 表示进程不存在 */
  commandLine: string | null;
}

export function queryProcessCommandLine(pid: number): ProcessCommandLineQuery {
  if (!Number.isInteger(pid) || pid <= 0) {
    return { ok: false, commandLine: null };
  }
  try {
    if (process.platform === 'linux') {
      const cmdline = readFileSync(`/proc/${pid}/cmdline`, 'utf-8').replace(/\0/g, ' ').trim();
      return { ok: true, commandLine: cmdline.length > 0 ? cmdline : null };
    }
    if (process.platform === 'win32') {
      const result = spawnSync('powershell', ['-NoProfile', '-Command',
        `$p = Get-CimInstance Win32_Process -Filter 'ProcessId=${pid}'; if ($p) { $p.CommandLine }`],
        { encoding: 'utf-8', windowsHide: true, timeout: 5000 });
      if (result.error || result.status !== 0) {
        return { ok: false, commandLine: null };
      }
      const text = (result.stdout ?? '').trim();
      return { ok: true, commandLine: text.length > 0 ? text : null };
    }
    const result = spawnSync('ps', ['-p', String(pid), '-o', 'command='], { encoding: 'utf-8' });
    if (result.error) {
      return { ok: false, commandLine: null };
    }
    if (result.status !== 0) {
      if (result.status === 1 && !(result.stderr ?? '').trim()) {
        return { ok: true, commandLine: null };
      }
      return { ok: false, commandLine: null };
    }
    const text = (result.stdout ?? '').trim();
    return { ok: true, commandLine: text.length > 0 ? text : null };
  } catch (error) {
    if ((error as NodeJS.ErrnoException)?.code === 'ENOENT') {
      return { ok: true, commandLine: null };
    }
    return { ok: false, commandLine: null };
  }
}

/**
 * 按本次启动注入的实例令牌查找残留的后端进程。
 * 令牌是每次启动生成的 UUID，且命令行必须同时包含后端标识，不会命中其他 Java 程序或其他 MusicBridge 实例。
 */
export function findBackendProcessIdsByToken(instanceToken: string): number[] {
  if (!instanceToken) {
    return [];
  }
  try {
    if (process.platform === 'win32') {
      const marker = `${INSTANCE_MARKER_PROPERTY}${instanceToken}`.toLowerCase();
      // 查询用的 PowerShell 自身命令行也包含脚本中的标识与令牌，必须排除
      const script =
        `Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -ne $PID -and $_.CommandLine -and ` +
        `$_.CommandLine.ToLower().Contains('musicbridge-backend') -and ` +
        `$_.CommandLine.ToLower().Contains('${marker.replace(/'/g, "''")}') } | ` +
        `Select-Object -ExpandProperty ProcessId`;
      const result = spawnSync('powershell', ['-NoProfile', '-Command', script], {
        encoding: 'utf-8',
        windowsHide: true,
        timeout: 8000
      });
      if (result.error || result.status !== 0) {
        return [];
      }
      return (result.stdout ?? '')
        .split(/\r?\n/)
        .map((line) => Number.parseInt(line.trim(), 10))
        .filter((value) => Number.isInteger(value) && value > 0 && value !== process.pid);
    }
    const result = spawnSync('ps', ['-eo', 'pid=,command='], { encoding: 'utf-8' });
    if (result.error || result.status !== 0) {
      return [];
    }
    const pids: number[] = [];
    for (const line of (result.stdout ?? '').split(/\r?\n/)) {
      const match = line.match(/^\s*(\d+)\s+(.*)$/);
      if (!match) {
        continue;
      }
      const pid = Number.parseInt(match[1], 10);
      if (pid > 0 && pid !== process.pid && matchesBackendCommandLine(match[2], instanceToken)) {
        pids.push(pid);
      }
    }
    return pids;
  } catch {
    return [];
  }
}

export function isOurBackendProcess(pid: number, instanceToken?: string | null): boolean {
  const query = queryProcessCommandLine(pid);
  return query.ok && query.commandLine !== null
    && matchesBackendCommandLine(query.commandLine, instanceToken);
}

/**
 * 命令行是否属于当前 MusicBridge 实例的后端进程。
 * 必须包含 musicbridge-backend 标识；带实例令牌时还必须包含本次启动注入的令牌，
 * 避免 PID 复用或其他 MusicBridge 实例被误杀。
 */
export function matchesBackendCommandLine(commandLine: string, instanceToken?: string | null): boolean {
  const lower = commandLine.toLowerCase();
  if (!lower.includes('musicbridge-backend')) {
    return false;
  }
  if (instanceToken) {
    const marker = `${INSTANCE_MARKER_PROPERTY}${instanceToken}`.toLowerCase();
    return lower.includes(marker);
  }
  return true;
}
