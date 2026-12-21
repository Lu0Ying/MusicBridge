/**
 * 采集工作窗口（隐藏）：只做一件事——拿到系统音频 loopback 流，
 * 用 AudioWorklet 取单声道 PCM，攒满 10 秒后把 PCM 交给主进程编码 WAV 并上传。
 * 这里不做任何上传、不接触令牌、不落盘。
 */

const SAMPLE_RATE = 44100;
const DURATION_MS = 10000;
const LEVEL_INTERVAL_MS = 250;

interface CaptureWorkerBridge {
  ready: () => void;
  started: (sampleRate: number) => void;
  level: (value: number) => void;
  chunk: (payload: {
    pcm: ArrayBuffer;
    frames: number;
    sampleRate: number;
    rms: number;
    peak: number;
  }) => void;
  error: (message: string) => void;
  ended: () => void;
  onCommand: (callback: (command: string) => void) => () => void;
}

declare global {
  interface Window {
    captureWorker: CaptureWorkerBridge;
  }
}

const WORKLET_SOURCE = `
class PcmTap extends AudioWorkletProcessor {
  process(inputs) {
    const input = inputs[0];
    if (!input || input.length === 0) {
      return true;
    }
    const frames = input[0].length;
    const mono = new Float32Array(frames);
    for (let channel = 0; channel < input.length; channel += 1) {
      const data = input[channel];
      for (let i = 0; i < frames; i += 1) {
        mono[i] += data[i] / input.length;
      }
    }
    this.port.postMessage(mono, [mono.buffer]);
    return true;
  }
}
registerProcessor('pcm-tap', PcmTap);
`;

let stream: MediaStream | null = null;
let audioContext: AudioContext | null = null;
let sourceNode: MediaStreamAudioSourceNode | null = null;
let workletNode: AudioWorkletNode | null = null;
let silentGain: GainNode | null = null;
let levelTimer: number | null = null;
let chunks: Float32Array[] = [];
let frames = 0;
let sumSquares = 0;
let peak = 0;
let active = false;
let finishing = false;

function reportError(message: string): void {
  window.captureWorker.error(message);
  void teardown();
}

function releaseTracks(): void {
  if (!stream) {
    return;
  }
  for (const track of stream.getTracks()) {
    track.stop();
  }
  stream = null;
}

async function openStream(): Promise<MediaStream> {
  try {
    return await navigator.mediaDevices.getDisplayMedia({ audio: true, video: false });
  } catch (error) {
    // 部分 Chromium 版本要求同时请求视频轨道，拿到音轨后立即停掉视频轨道
    const message = error instanceof Error ? error.message : String(error);
    console.warn(`首次请求系统音频失败（${message}），尝试带视频轨道的兼容方式`);
    const fallback = await navigator.mediaDevices.getDisplayMedia({ audio: true, video: true });
    for (const track of fallback.getVideoTracks()) {
      track.stop();
    }
    return fallback;
  }
}

async function start(): Promise<void> {
  if (active) {
    return;
  }
  active = true;
  chunks = [];
  frames = 0;
  sumSquares = 0;
  peak = 0;

  try {
    stream = await openStream();
  } catch (error) {
    active = false;
    reportError(`无法获取系统音频：${error instanceof Error ? error.message : String(error)}`);
    return;
  }

  const audioTracks = stream.getAudioTracks();
  if (audioTracks.length === 0) {
    active = false;
    reportError('系统音频流中没有音轨（可能被系统策略拒绝）');
    return;
  }

  audioTracks[0].addEventListener('ended', () => {
    if (active && !finishing) {
      window.captureWorker.ended();
    }
  });

  const context = new AudioContext({ sampleRate: SAMPLE_RATE });
  audioContext = context;
  try {
    const workletUrl = URL.createObjectURL(new Blob([WORKLET_SOURCE], { type: 'text/javascript' }));
    await context.audioWorklet.addModule(workletUrl);
    URL.revokeObjectURL(workletUrl);

    sourceNode = context.createMediaStreamSource(new MediaStream(audioTracks));
    workletNode = new AudioWorkletNode(context, 'pcm-tap');
    workletNode.port.onmessage = (event: MessageEvent<Float32Array>) => {
      const data = event.data;
      if (!(data instanceof Float32Array)) {
        return;
      }
      chunks.push(data);
      frames += data.length;
      for (let i = 0; i < data.length; i += 1) {
        sumSquares += data[i] * data[i];
        const abs = Math.abs(data[i]);
        if (abs > peak) {
          peak = abs;
        }
      }
      if (frames >= context.sampleRate * (DURATION_MS / 1000)) {
        finishChunk();
      }
    };

    // 用 0 增益接到 destination，保证 worklet 持续被驱动且不产生本地回声
    silentGain = context.createGain();
    silentGain.gain.value = 0;
    sourceNode.connect(workletNode);
    workletNode.connect(silentGain);
    silentGain.connect(context.destination);

    await context.resume();
    window.captureWorker.started(context.sampleRate);
    levelTimer = window.setInterval(() => {
      const rms = frames > 0 ? Math.sqrt(sumSquares / frames) : 0;
      window.captureWorker.level(Math.min(1, rms * 8));
    }, LEVEL_INTERVAL_MS);
  } catch (error) {
    active = false;
    reportError(`采集管线初始化失败：${error instanceof Error ? error.message : String(error)}`);
  }
}

function finishChunk(): void {
  if (finishing) {
    return;
  }
  finishing = true;
  if (levelTimer !== null) {
    clearInterval(levelTimer);
    levelTimer = null;
  }
  const sampleRate = audioContext?.sampleRate ?? SAMPLE_RATE;
  const merged = new Float32Array(frames);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.length;
  }
  const rms = frames > 0 ? Math.sqrt(sumSquares / frames) : 0;
  window.captureWorker.chunk({
    pcm: merged.buffer,
    frames,
    sampleRate,
    rms,
    peak
  });
  chunks = [];
  frames = 0;
  void teardown();
}

async function teardown(): Promise<void> {
  if (levelTimer !== null) {
    clearInterval(levelTimer);
    levelTimer = null;
  }
  try {
    workletNode?.port.close();
    workletNode?.disconnect();
    sourceNode?.disconnect();
    silentGain?.disconnect();
  } catch {
    // 忽略断开异常
  }
  workletNode = null;
  sourceNode = null;
  silentGain = null;
  releaseTracks();
  const context = audioContext;
  audioContext = null;
  if (context) {
    try {
      await context.close();
    } catch {
      // 忽略关闭异常
    }
  }
  active = false;
  finishing = false;
}

window.captureWorker.onCommand((command) => {
  if (command === 'begin') {
    void start();
  } else if (command === 'stop') {
    void teardown();
  }
});

window.captureWorker.ready();

export {};
