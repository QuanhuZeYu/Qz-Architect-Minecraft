package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 每名玩家有自己的准入与关闭屏障；同用途共用线程，每个执行位轮转一片再排尾。 */
final class SessionWorker extends AbstractExecutorService {

    private static final Map<String, ThreadPoolExecutor> POOLS = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor pool;
    private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
    private final String purpose;
    private final int capacity, width;
    private final Runnable drained;
    private int running, admitted;
    private boolean closed, terminated;
    private Runnable cleanup;

    SessionWorker(String name, String purpose, int pending, Runnable drained) {
        this(name, purpose, pending, 1, drained);
    }

    SessionWorker(String name, String purpose, int pending, int parallelism, Runnable drained) {
        this.purpose = purpose;
        this.capacity = pending;
        this.width = parallelism;
        this.drained = drained;
        pool = POOLS.computeIfAbsent(name, key -> {
            // 队列中每个会话至多 width 个执行位；后台没有玩家对象或世界的常驻引用。
            ThreadPoolExecutor shared = new ThreadPoolExecutor(parallelism, parallelism, 2, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), action -> {
                    Thread thread = new Thread(action, key);
                    thread.setDaemon(false);
                    return thread;
                });
            shared.allowCoreThreadTimeOut(true);
            return shared;
        });
    }

    @Override
    public synchronized void execute(Runnable action) {
        java.util.Objects.requireNonNull(action);
        if (closed || admitted >= capacity) throw new RejectedExecutionException(busyMessage());
        admitted++;
        enqueue(() -> {
            try {
                action.run();
            } finally {
                completed();
            }
        });
    }

    /** 一个逻辑任务只占一个位置；分片续行期间不归还该位置。 */
    synchronized void executeSlices(java.util.function.BooleanSupplier step, Runnable release) {
        if (closed || admitted >= capacity) throw new RejectedExecutionException(busyMessage());
        admitted++;
        class Slice implements Runnable {
            @Override
            public void run() {
                boolean yielded = false;
                try {
                    if (!step.getAsBoolean()) {
                        synchronized (SessionWorker.this) {
                            if (!closed) {
                                waiting.addLast(this);
                                yielded = true;
                            }
                        }
                    }
                } finally {
                    if (!yielded) {
                        try {
                            release.run();
                        } finally {
                            completed();
                        }
                    }
                }
            }
        }
        enqueue(new Slice());
    }

    private synchronized void completed() {
        admitted--;
    }

    private void enqueue(Runnable task) {
        waiting.addLast(task);
        dispatch();
    }

    private void dispatch() {
        if (running < width && !waiting.isEmpty()) {
            Runnable task = waiting.removeFirst();
            running++;
            pool.execute(() -> {
                try {
                    task.run();
                } finally {
                    synchronized (SessionWorker.this) {
                        running--;
                        dispatch();
                    }
                }
            });
        } else if (closed && running == 0 && cleanup != null) {
            Runnable last = cleanup;
            cleanup = null;
            pool.execute(() -> terminate(last));
        }
    }

    private void terminate(Runnable last) {
        try {
            last.run();
        } finally {
            synchronized (this) {
                terminated = true;
                notifyAll();
            }
            drained.run();
        }
    }

    String busyMessage() {
        return purpose + "任务队列已满或已关闭，请稍后重试";
    }

    synchronized void finish(Runnable action) {
        if (closed) return;
        closed = true;
        cleanup = action;
        dispatch();
    }

    @Override
    public void shutdown() {
        finish(() -> {});
    }

    @Override
    public List<Runnable> shutdownNow() {
        // 已受理的工作持有文件租约，必须经所属任务归还。
        shutdown();
        return Collections.emptyList();
    }

    @Override
    public synchronized boolean isShutdown() {
        return closed;
    }

    @Override
    public synchronized boolean isTerminated() {
        return terminated;
    }

    @Override
    public synchronized boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long remaining = unit.toNanos(timeout);
        long start = System.nanoTime();
        while (!terminated && remaining > 0) {
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
            remaining = unit.toNanos(timeout) - (System.nanoTime() - start);
        }
        return terminated;
    }
}
