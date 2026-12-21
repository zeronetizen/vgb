package top.niunaijun.blackbox.fake.service;

import android.app.job.JobInfo;
import android.content.Context;
import android.os.IBinder;

import java.lang.reflect.Method;

import black.android.app.job.BRIJobSchedulerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Job scheduler answers for guest processes.
 *
 * The platform interface shapes are package-first:
 * schedule(String packageName, JobInfo job),
 * enqueue(String packageName, JobInfo job, JobWorkItem work, int userId),
 * cancel(String packageName, int jobId, int userId),
 * cancelAll(String packageName, int userId).
 * The host service only accepts the host package and host user, and
 * the job service component must be the proxy service for the guest
 * process, so each argument is answered in host terms before the
 * call is forwarded.
 */
public class IJobServiceProxy extends BinderInvocationStub {
    public static final String TAG = "JobServiceStub";

    public IJobServiceProxy() {
        super(BRServiceManager.get().getService(Context.JOB_SCHEDULER_SERVICE));
    }

    @Override
    protected Object getWho() {
        IBinder jobScheduler = BRServiceManager.get().getService("jobscheduler");
        return BRIJobSchedulerStub.get().asInterface(jobScheduler);
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.JOB_SCHEDULER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    /**
     * Answer every argument in host terms, in place: the package name
     * becomes the host package, a JobInfo becomes its proxy-service
     * form, and a user id becomes the host user. Job ids and work
     * items pass through unchanged.
     */
    private static void answerArgs(String where, Object[] args) {
        if (args == null) {
            return;
        }
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof JobInfo) {
                JobInfo jobInfo = (JobInfo) arg;
                JobInfo proxyJobInfo = BlackBoxCore.getBJobManager().schedule(jobInfo);
                if (proxyJobInfo != null) {
                    args[i] = proxyJobInfo;
                }
                Slog.d(TAG, "dbg " + where + " job id=" + jobInfo.getId()
                        + " service=" + jobInfo.getService()
                        + " proxy=" + (proxyJobInfo != null
                                ? proxyJobInfo.getService() : null));
            } else if (arg instanceof String && i == 0) {
                Slog.d(TAG, "dbg " + where + " package " + arg
                        + " -> " + BlackBoxCore.getHostPkg());
                args[i] = BlackBoxCore.getHostPkg();
            } else if (arg instanceof Integer && i == args.length - 1
                    && (Integer) arg >= 0 && (Integer) arg < 100) {
                // Trailing user id. Job ids sit before it and pass
                // through; a lone trailing small int on these calls
                // is the user.
                args[i] = BlackBoxCore.getHostUserId();
            }
        }
    }

    @ProxyMethod("schedule")
    public static class Schedule extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            answerArgs("schedule", args);
            Object result = method.invoke(who, args);
            Slog.d(TAG, "dbg schedule result=" + result);
            return result;
        }
    }

    @ProxyMethod("scheduleAsPackage")
    public static class ScheduleAsPackage extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            answerArgs("scheduleAsPackage", args);
            Object result = method.invoke(who, args);
            Slog.d(TAG, "dbg scheduleAsPackage result=" + result);
            return result;
        }
    }

    @ProxyMethod("enqueue")
    public static class Enqueue extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            answerArgs("enqueue", args);
            Object result = method.invoke(who, args);
            Slog.d(TAG, "dbg enqueue result=" + result);
            return result;
        }
    }

    @ProxyMethod("cancel")
    public static class Cancel extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // cancel(String packageName, int jobId, int userId): the
            // job id is the middle argument and keeps its value, the
            // package and user are answered in host terms.
            if (args != null && args.length >= 3) {
                args[0] = BlackBoxCore.getHostPkg();
                args[args.length - 1] = BlackBoxCore.getHostUserId();
            }
            Slog.d(TAG, "dbg cancel args=" + java.util.Arrays.toString(args));
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("cancelAll")
    public static class CancelAll extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null && args.length >= 1) {
                args[0] = BlackBoxCore.getHostPkg();
            }
            if (args != null && args.length >= 2) {
                args[args.length - 1] = BlackBoxCore.getHostUserId();
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getAllPendingJobs")
    public static class GetAllPendingJobs extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null && args.length >= 1 && args[0] instanceof String) {
                args[0] = BlackBoxCore.getHostPkg();
            }
            if (args != null && args.length >= 2) {
                args[args.length - 1] = BlackBoxCore.getHostUserId();
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getPendingJob")
    public static class GetPendingJob extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // getPendingJob(String packageName, int userId, int jobId)
            if (args != null && args.length >= 1 && args[0] instanceof String) {
                args[0] = BlackBoxCore.getHostPkg();
            }
            if (args != null && args.length >= 3) {
                args[1] = BlackBoxCore.getHostUserId();
            }
            return method.invoke(who, args);
        }
    }
}
