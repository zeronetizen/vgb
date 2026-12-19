package top.niunaijun.blackbox.moduleapi;

/**
 * Callback registered around a guest method through
 * {@link ModuleContext#replace}.
 *
 * {@link #before} runs before the original method. Changing
 * {@link CallParams#thisObject} or {@link CallParams#args} changes
 * what the original method receives. Calling
 * {@link CallParams#setResult} in {@code before} skips the original
 * method and returns that value to the caller.
 *
 * {@link #after} runs after the original method (or after a skipped
 * call). {@link CallParams#getResult} holds the value about to be
 * returned; {@link CallParams#setResult} replaces it.
 */
public abstract class MethodCallback {

    public void before(CallParams params) throws Throwable {
    }

    public void after(CallParams params) throws Throwable {
    }
}
