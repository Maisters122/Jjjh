import test from 'node:test';
import assert from 'node:assert/strict';
import {
  classifyMediaPipeStderrMessage,
  createMediaPipePrintErrHandler,
  prepareMediaPipeModuleLogging,
} from './mediapipeLogFilter';

test('classifyMediaPipeStderrMessage downgrades TFLite XNNPACK INFO notice and Abseil logs appropriately', () => {
  assert.equal(
    classifyMediaPipeStderrMessage(['INFO: Created TensorFlow Lite XNNPACK delegate for CPU.']),
    'info',
  );
  assert.equal(
    classifyMediaPipeStderrMessage([
      'I1208 15:20:53.094000 2333264 gl_context.cc:408] GL version: 3.0',
    ]),
    'info',
  );
  assert.equal(
    classifyMediaPipeStderrMessage([
      'WARNING: Feedback tensors disabled for single signature model.',
    ]),
    'warn',
  );
  assert.equal(
    classifyMediaPipeStderrMessage([
      'W1208 15:20:53.553999 2333264 inference_feedback_manager.cc:121] Feedback manager requires a model',
    ]),
    'warn',
  );
});

test('classifyMediaPipeStderrMessage keeps genuine MediaPipe/WASM errors as error', () => {
  assert.equal(
    classifyMediaPipeStderrMessage(['ERROR: Graph execution failed due to invalid input tensor']),
    'error',
  );
  assert.equal(classifyMediaPipeStderrMessage(['Aborted(native code called abort())']), 'error');
  assert.equal(classifyMediaPipeStderrMessage(['F1208 15:20:53.000 Check failed']), 'error');
  assert.equal(classifyMediaPipeStderrMessage([]), 'error');
});

test('createMediaPipePrintErrHandler routes messages to matching logger channels', () => {
  const calls: Array<{ level: 'info' | 'warn' | 'error'; args: unknown[] }> = [];
  const handler = createMediaPipePrintErrHandler({
    info: (...args) => calls.push({ level: 'info', args }),
    warn: (...args) => calls.push({ level: 'warn', args }),
    error: (...args) => calls.push({ level: 'error', args }),
  });

  handler('INFO: Created TensorFlow Lite XNNPACK delegate for CPU.');
  handler('W1208 15:20:53.364999 2333264 gl_context.cc:1136] OpenGL error checking is disabled');
  handler('RuntimeError: memory access out of bounds');

  assert.deepEqual(calls, [
    { level: 'info', args: ['INFO: Created TensorFlow Lite XNNPACK delegate for CPU.'] },
    {
      level: 'warn',
      args: ['W1208 15:20:53.364999 2333264 gl_context.cc:1136] OpenGL error checking is disabled'],
    },
    { level: 'error', args: ['RuntimeError: memory access out of bounds'] },
  ]);
});

test('prepareMediaPipeModuleLogging sets Module.printErr, preserves custom fields, and restores safely', () => {
  const fakeGlobal: Record<string, unknown> = {};
  const customErr = () => {};
  const guard = prepareMediaPipeModuleLogging(fakeGlobal, customErr);

  const mod = fakeGlobal.Module as Record<string, unknown>;
  assert.equal(typeof mod, 'object');
  assert.equal(mod.printErr, customErr);

  guard.restore();
  assert.equal('Module' in fakeGlobal, false);

  // Preserves pre-existing Module properties and does not clobber if MediaPipe already cleared Module
  fakeGlobal.Module = { preloaded: true };
  const guard2 = prepareMediaPipeModuleLogging(fakeGlobal, customErr);
  const mod2 = fakeGlobal.Module as Record<string, unknown>;
  assert.equal(mod2.preloaded, true);
  assert.equal(mod2.printErr, customErr);

  // Simulate @mediapipe/tasks-vision clearing self.Module = undefined after ModuleFactory finishes
  fakeGlobal.Module = undefined;
  guard2.restore();
  assert.equal(fakeGlobal.Module, undefined);
});
