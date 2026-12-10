export type MediaPipeLogLevel = 'info' | 'warn' | 'error';

export interface MediaPipeConsoleLogger {
  info: (...args: unknown[]) => void;
  warn: (...args: unknown[]) => void;
  error: (...args: unknown[]) => void;
}

export interface MediaPipeModuleGuard {
  restore: () => void;
}

const INFO_PREFIX_RE = /^(?:INFO:|I\d{4}\s)/;
const WARN_PREFIX_RE = /^(?:WARNING:|WARN:|W\d{4}\s)/;

function extractLogText(args: readonly unknown[]): string {
  for (const arg of args) {
    if (typeof arg === 'string') {
      const trimmed = arg.trimStart();
      if (trimmed.length > 0) return trimmed;
    } else if (arg !== null && arg !== undefined) {
      return String(arg).trimStart();
    }
  }
  return '';
}

/**
 * Classifies Emscripten stderr lines from MediaPipe / TensorFlow Lite so benign
 * informational notices (e.g. "INFO: Created TensorFlow Lite XNNPACK delegate for CPU.")
 * are not misreported as console errors, while genuine failures remain errors.
 */
export function classifyMediaPipeStderrMessage(args: readonly unknown[]): MediaPipeLogLevel {
  const text = extractLogText(args);
  if (!text) return 'error';
  if (INFO_PREFIX_RE.test(text)) return 'info';
  if (WARN_PREFIX_RE.test(text)) return 'warn';
  return 'error';
}

export function createMediaPipePrintErrHandler(
  logger: MediaPipeConsoleLogger = {
    info: (...args) => console.info(...args),
    warn: (...args) => console.warn(...args),
    error: (...args) => console.error(...args),
  },
): (...args: unknown[]) => void {
  return (...args: unknown[]) => {
    const level = classifyMediaPipeStderrMessage(args);
    if (level === 'info') {
      logger.info(...args);
      return;
    }
    if (level === 'warn') {
      logger.warn(...args);
      return;
    }
    logger.error(...args);
  };
}

/**
 * Attaches `Module.printErr` on `self`/`globalThis` immediately before calling
 * `HandLandmarker.createFromOptions` so `@mediapipe/tasks-vision` forwards it into
 * Emscripten `ModuleFactory` instead of binding `stderr` directly to `console.error`.
 */
export function prepareMediaPipeModuleLogging(
  targetGlobal: Record<string, unknown> = (
    typeof self !== 'undefined' ? self : globalThis
  ) as unknown as Record<string, unknown>,
  printErr: (...args: unknown[]) => void = createMediaPipePrintErrHandler(),
): MediaPipeModuleGuard {
  const hadModuleProp = Object.prototype.hasOwnProperty.call(targetGlobal, 'Module');
  const previousModule = targetGlobal.Module;
  const existingObj =
    previousModule !== null && typeof previousModule === 'object'
      ? (previousModule as Record<string, unknown>)
      : null;

  const configuredModule: Record<string, unknown> = {
    ...(existingObj ?? {}),
    printErr:
      existingObj && typeof existingObj.printErr === 'function'
        ? existingObj.printErr
        : printErr,
  };

  targetGlobal.Module = configuredModule;

  return {
    restore: () => {
      // @mediapipe/tasks-vision clears `self.Module = undefined` after ModuleFactory resolves;
      // only restore if our temporary object is still sitting on `targetGlobal.Module`.
      if (targetGlobal.Module !== configuredModule) return;
      if (hadModuleProp) {
        targetGlobal.Module = previousModule;
      } else {
        delete targetGlobal.Module;
      }
    },
  };
}
