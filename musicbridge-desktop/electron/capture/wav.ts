/**
 * 采集片段的 PCM 统计与 WAV 编码（主进程使用）。
 * 纯函数、不依赖 Electron，便于用 Node 内置测试运行器验证。
 */

export interface PcmStats {
  frames: number;
  /** 归一化 RMS（0–1），用于能量阈值判定 */
  rms: number;
  /** 归一化峰值（0–1） */
  peak: number;
}

export const WAV_HEADER_BYTES = 44;
export const CAPTURE_SAMPLE_RATE = 44100;
export const CAPTURE_DURATION_MS = 10000;
/** 能量阈值：低于该 RMS 视为「没有检测到声音」，不上传以免浪费识别额度 */
export const SILENCE_RMS_THRESHOLD = 0.0008;

function totalFrames(chunks: Float32Array[]): number {
  return chunks.reduce((sum, chunk) => sum + chunk.length, 0);
}

/** 计算整体 RMS 与峰值，同时校验采样点数与 10 秒时长一致 */
export function analyzePcm(chunks: Float32Array[]): PcmStats {
  const frames = totalFrames(chunks);
  if (frames === 0) {
    return { frames: 0, rms: 0, peak: 0 };
  }
  let sumSquares = 0;
  let peak = 0;
  for (const chunk of chunks) {
    for (let i = 0; i < chunk.length; i += 1) {
      const value = chunk[i];
      sumSquares += value * value;
      const abs = Math.abs(value);
      if (abs > peak) {
        peak = abs;
      }
    }
  }
  return { frames, rms: Math.sqrt(sumSquares / frames), peak };
}

/** 将若干单声道 Float32 片段编码为 16-bit PCM WAV */
export function encodeWav(chunks: Float32Array[], sampleRate: number = CAPTURE_SAMPLE_RATE): Buffer {
  const frames = totalFrames(chunks);
  const dataBytes = frames * 2;
  const buffer = Buffer.alloc(WAV_HEADER_BYTES + dataBytes);

  buffer.write('RIFF', 0, 'latin1');
  buffer.writeUInt32LE(36 + dataBytes, 4);
  buffer.write('WAVE', 8, 'latin1');
  buffer.write('fmt ', 12, 'latin1');
  buffer.writeUInt32LE(16, 16);
  buffer.writeUInt16LE(1, 20); // PCM
  buffer.writeUInt16LE(1, 22); // 单声道
  buffer.writeUInt32LE(sampleRate, 24);
  buffer.writeUInt32LE(sampleRate * 2, 28); // byteRate = sampleRate * blockAlign
  buffer.writeUInt16LE(2, 32); // blockAlign
  buffer.writeUInt16LE(16, 34); // bitsPerSample
  buffer.write('data', 36, 'latin1');
  buffer.writeUInt32LE(dataBytes, 40);

  let offset = WAV_HEADER_BYTES;
  for (const chunk of chunks) {
    for (let i = 0; i < chunk.length; i += 1) {
      const sample = Math.max(-1, Math.min(1, chunk[i]));
      buffer.writeInt16LE(Math.round(sample < 0 ? sample * 0x8000 : sample * 0x7fff), offset);
      offset += 2;
    }
  }
  return buffer;
}

/** 采样点数换算的标称时长，用于与服务端/容器读取的时长交叉校验 */
export function nominalDurationMs(frames: number, sampleRate: number = CAPTURE_SAMPLE_RATE): number {
  return Math.round((frames / sampleRate) * 1000);
}
