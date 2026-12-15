package club.heiqi.qz_architect.platform.forge.remote;

import java.io.DataInput;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import org.apache.logging.log4j.LogManager;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;

/** 每连接串行传输。接收方每次只授予一个窗口，后台写完再续领；发送方每 tick 至多交出一个窗口。 */
public final class CardTransfer {

    private static final int UPLOAD = 20;
    private static final int DOWNLOAD = 21;
    private static final int PULL = 22;
    private static final int DATA = 23;
    private static final int DONE = 24;
    private static final int ABORT = 25;
    private static final int CHUNK = 20 * 1024;
    // 一个磁盘窗口覆盖两个网络发送批次，减少大图为往返与落盘空等的时间。
    private static final int WINDOW = 32 * CHUNK;
    private static final int CONCURRENT = 64;
    private static final Semaphore SLOTS = new Semaphore(CONCURRENT);
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(CONCURRENT), action -> {
            Thread thread = new Thread(action, "Qz-Architect-CardIO");
            thread.setDaemon(true);
            return thread;
        });

    static {
        IO.allowCoreThreadTimeOut(true);
    }

    private enum Phase {
        START, DISK, REQUEST, WAIT_PULL, READ, SEND, RECEIVE, WAIT_DONE, COMPLETE, FAILED
    }

    private enum Failure {
        BUSY("蓝图传输繁忙，请稍后重试"),
        DISABLED("服务器已禁用蓝图上传"),
        LIMIT("蓝图超过暂存或存储额度"),
        FILE("蓝图缺失、内容冲突、校验失败或磁盘不可用"),
        TIMEOUT("蓝图传输超时"),
        CLOSED("蓝图连接已关闭");

        final String message;

        Failure(String message) {
            this.message = message;
        }
    }

    private final boolean serverSide;
    private final BlueprintIndex index;
    private final Wire.Sender sender;
    private final Consumer<Runnable> post;
    private final BooleanSupplier allowUpload;
    private final LongSupplier temporaryLimit;
    private final LongSupplier storageLimit;
    private final ArrayDeque<Transfer> waiting = new ArrayDeque<>();
    private final ArrayDeque<Transfer> captures = new ArrayDeque<>();
    private CompletableFuture<?> cleanup = CompletableFuture.completedFuture(null);
    private Transfer current;
    private long sequence;
    private boolean closed;

    public CardTransfer(boolean serverSide, BlueprintIndex index, Wire.Sender sender, Consumer<Runnable> post) {
        this(serverSide, index, sender, post, () -> true, () -> serverSide ? 1L << 30 : Long.MAX_VALUE,
            () -> serverSide ? 4L << 30 : Long.MAX_VALUE);
    }

    public CardTransfer(boolean serverSide, BlueprintIndex index, Wire.Sender sender, Consumer<Runnable> post,
        BooleanSupplier allowUpload, LongSupplier maxTemporaryBytes, LongSupplier maxStorageBytes) {
        this.serverSide = serverSide;
        this.index = index;
        this.sender = sender;
        this.post = post;
        this.allowUpload = allowUpload;
        this.temporaryLimit = maxTemporaryBytes;
        this.storageLimit = maxStorageBytes;
    }

    void upload(BlueprintIndex source, BlueprintIdentity id, Consumer<Outcome<BlueprintIdentity>> reply) {
        enqueue(true, source, id, reply);
    }

    void download(BlueprintIndex destination, BlueprintIdentity id, Consumer<Outcome<BlueprintIdentity>> reply) {
        enqueue(false, destination, id, reply);
    }

    private void enqueue(boolean upload, BlueprintIndex store, BlueprintIdentity id,
        Consumer<Outcome<BlueprintIdentity>> reply) {
        if (serverSide) throw new IllegalStateException("只允许客户端发起蓝图传输");
        // 本人捕获优先于投影预取。编号在实际发送顺序确定后分配。
        ArrayDeque<Transfer> queue = !upload && store == index ? captures : waiting;
        if (closed || queue.size() >= 256) {
            reply.accept(Outcome.failed(closed ? Failure.CLOSED.message : Failure.BUSY.message));
            return;
        }
        queue.addLast(new Transfer(0, upload, store, id, reply));
    }

    public void receive(int opcode, DataInput input) throws IOException {
        long ticket = input.readLong();
        if (opcode == UPLOAD || opcode == DOWNLOAD) {
            if (!serverSide || closed || current != null || ticket <= sequence) {
                throw new IOException("无效或重复的蓝图传输请求");
            }
            current = new Transfer(ticket, opcode == UPLOAD, index, Wire.identity(input), null);
            sequence = ticket;
            return;
        }
        // 取消时对端已发出的窗口可能仍在路上；消费余帧，但不允许它们触碰下一次传输。
        Transfer job = current != null && current.ticket == ticket ? current : null;
        switch (opcode) {
            case PULL:
                long offset = input.readLong();
                if (job == null || job.phase == Phase.FAILED) return;
                if (job.phase != Phase.WAIT_PULL || job.offset != offset) throw new IOException("蓝图窗口错位");
                job.phase = Phase.READ;
                break;
            case DATA:
                long position = input.readLong();
                long length = input.readLong();
                byte[] bytes = Wire.bytes(input, CHUNK);
                if (job == null || job.phase == Phase.FAILED) return;
                job.accept(position, length, bytes);
                break;
            case DONE:
                if (job == null) return;
                if (job.phase != Phase.WAIT_DONE && !(job.phase == Phase.WAIT_PULL && job.offset == 0)) {
                    throw new IOException("蓝图传输尚未完成");
                }
                job.finish(null);
                break;
            case ABORT:
                Failure failure = Wire.enumeration(input, Failure.values());
                if (job != null) job.finish(failure);
                break;
            default:
                throw new IOException("未知蓝图传输消息");
        }
    }

    int progress(BlueprintIdentity identity, boolean upload) {
        Transfer job = current;
        if (job == null || job.upload != upload || job.size == 0 || !job.identity.equals(identity)) return -1;
        return (int) (100.0 * job.offset / job.size);
    }

    public void tick() {
        // 上一窗口取消后，先归还暂存空间，再允许该连接新建暂存卡。
        if (closed || !cleanup.isDone()) return;
        if (current == null) {
            current = captures.isEmpty() ? waiting.pollFirst() : captures.removeFirst();
            if (current == null) return;
            current.ticket = ++sequence;
        }
        try {
            current.advance();
        } catch (RejectedExecutionException busy) {
            // Wire 同步编码成功才推进游标；拥塞时下一 tick 从未发送的块继续。
        }
    }

    public void close() {
        if (closed) return;
        closed = true;
        if (current != null) current.finish(Failure.CLOSED);
        while (!captures.isEmpty()) captures.remove().reply.accept(Outcome.failed(Failure.CLOSED.message));
        while (!waiting.isEmpty()) waiting.remove().reply.accept(Outcome.failed(Failure.CLOSED.message));
    }

    private final class Transfer {

        long ticket;
        final boolean upload;
        final BlueprintIdentity identity;
        final Consumer<Outcome<BlueprintIdentity>> reply;
        final CardFile file;
        CompletableFuture<?> disk = CompletableFuture.completedFuture(null);
        Phase phase = Phase.START;
        Failure failure;
        byte[] window;
        long offset;
        long size;
        int idle;
        boolean announced = serverSide;

        Transfer(long ticket, boolean upload, BlueprintIndex store, BlueprintIdentity identity,
            Consumer<Outcome<BlueprintIdentity>> reply) {
            this.ticket = ticket;
            this.upload = upload;
            this.identity = identity;
            this.reply = reply;
            file = new CardFile(store, identity);
        }

        void advance() {
            if (++idle > 6000) {
                if (phase == Phase.FAILED) {
                    finish(failure);
                    return;
                }
                fail(Failure.TIMEOUT);
            }
            boolean permitted = !serverSide || allowUpload.getAsBoolean();
            file.limits(permitted ? temporaryLimit.getAsLong() : 0, storageLimit.getAsLong());
            switch (phase) {
                case START:
                    // 连接已串行接纳。全服名额不足时保留请求，不占用窗口和文件，仍受空等上限约束。
                    if (!SLOTS.tryAcquire()) return;
                    window = new byte[WINDOW];
                    if (upload == serverSide) {
                        submit(file::reuse, found -> phase = found ? Phase.COMPLETE : Phase.REQUEST);
                    } else if (serverSide) {
                        phase = Phase.READ;
                    } else {
                        phase = Phase.REQUEST;
                    }
                    break;
                case REQUEST:
                    if (!announced) {
                        sender.send(upload ? UPLOAD : DOWNLOAD, out -> {
                            out.writeLong(ticket);
                            Wire.identity(out, identity);
                        });
                        announced = true;
                        phase = upload ? Phase.WAIT_PULL : Phase.RECEIVE;
                    } else if (!permitted) {
                        fail(Failure.DISABLED);
                    } else {
                        sender.send(PULL, out -> {
                            out.writeLong(ticket);
                            out.writeLong(offset);
                        });
                        phase = Phase.RECEIVE;
                    }
                    break;
                case READ:
                    submit(() -> file.read(offset, window), length -> {
                        size = length;
                        phase = Phase.SEND;
                    });
                    break;
                case SEND:
                    sendWindow();
                    break;
                case COMPLETE:
                    if (announced) sender.send(DONE, out -> out.writeLong(ticket));
                    finish(null);
                    break;
                case FAILED:
                    if (announced) {
                        sender.send(ABORT, out -> {
                            out.writeLong(ticket);
                            Wire.enumeration(out, failure);
                        });
                    }
                    finish(failure);
                    break;
                default:
                    break;
            }
        }

        private void sendWindow() {
            do {
                int count = (int) Math.min(CHUNK, size - offset);
                sender.send(DATA, out -> {
                    out.writeLong(ticket);
                    out.writeLong(offset);
                    out.writeLong(size);
                    out.writeInt(count);
                    out.write(window, (int) (offset % WINDOW), count);
                });
                offset += count;
                idle = 0;
            } while (offset < size && offset % WINDOW != 0);
            phase = offset == size ? Phase.WAIT_DONE : Phase.WAIT_PULL;
        }

        void accept(long position, long length, byte[] bytes) throws IOException {
            if (phase != Phase.RECEIVE || position != offset || length <= offset
                || offset != 0 && length != size || bytes.length != Math.min(CHUNK, length - offset)) {
                throw new IOException("蓝图块位置或长度不一致");
            }
            if (serverSide && !allowUpload.getAsBoolean()) {
                fail(Failure.DISABLED);
                return;
            }
            if (length > temporaryLimit.getAsLong() || length > storageLimit.getAsLong()) {
                fail(Failure.LIMIT);
                return;
            }
            size = length;
            int start = (int) (position % WINDOW);
            System.arraycopy(bytes, 0, window, start, bytes.length);
            offset += bytes.length;
            idle = 0;
            if (offset < size && offset % WINDOW != 0) return;
            submit(() -> {
                file.write(position - start, size, window);
                return offset == size;
            }, last -> phase = last ? Phase.COMPLETE : Phase.REQUEST);
        }

        private <T> void submit(Callable<T> work, Consumer<T> completed) {
            phase = Phase.DISK;
            CompletableFuture<T> task = CompletableFuture.supplyAsync(() -> {
                try {
                    return work.call();
                } catch (Exception error) {
                    throw new CompletionException(error);
                }
            }, IO);
            disk = task;
            task.whenComplete((result, error) -> post.accept(() -> {
                if (current != this || phase != Phase.DISK) return;
                idle = 0;
                if (error == null) {
                    completed.accept(result);
                } else {
                    LogManager.getLogger(CardTransfer.class).debug("蓝图传输失败：" + identity, error);
                    fail(Failure.FILE);
                }
            }));
        }

        private void fail(Failure reason) {
            file.cancel();
            failure = reason;
            phase = Phase.FAILED;
            idle = 0;
        }

        void finish(Failure reason) {
            current = null;
            file.cancel();
            if (window != null) {
                // 被取消的步骤仍可能持有文件句柄；等它退出再清理并归还接纳名额。
                cleanup = disk.handleAsync((ignored, error) -> {
                    try {
                        file.close();
                    } finally {
                        SLOTS.release();
                    }
                    return null;
                }, IO);
            }
            if (reply != null) {
                reply.accept(reason == null ? Outcome.ok(identity) : Outcome.failed(reason.message));
            }
        }
    }
}
