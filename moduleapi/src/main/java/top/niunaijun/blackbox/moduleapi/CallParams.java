package top.niunaijun.blackbox.moduleapi;

import java.lang.reflect.Method;

/**
 * One call passing through a registered callback. Instances are
 * created by the body; modules only read and write the fields.
 */
public final class CallParams {

    /** The method being called. */
    public final Method method;

    /** Receiver object, null for a static method. Writable in before. */
    public Object thisObject;

    /** Call arguments, never null. Writable in before. */
    public Object[] args;

    private Object result;
    private boolean resultSet;

    public CallParams(Method method, Object thisObject, Object[] args) {
        this.method = method;
        this.thisObject = thisObject;
        this.args = args == null ? new Object[0] : args;
    }

    /** Value about to be returned; meaningful in after. */
    public Object getResult() {
        return result;
    }

    /**
     * Sets the return value. In before this skips the original
     * method; in after this replaces the original return value.
     */
    public void setResult(Object result) {
        this.result = result;
        this.resultSet = true;
    }

    /** Body-side bookkeeping: whether setResult was called. */
    public boolean isResultSet() {
        return resultSet;
    }

    /** Body-side bookkeeping: seeds the original return value. */
    public void seedResult(Object result) {
        this.result = result;
        this.resultSet = false;
    }
}
