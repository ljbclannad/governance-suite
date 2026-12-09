package com.lx.governance.aichat.service;

import com.lx.governance.aichat.exception.ConversationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ConversationExecutionGuard {
    private final ConcurrentHashMap<String, ConversationLock> conversationLocks = new ConcurrentHashMap<>();
    private final long timeoutMs;

    public ConversationExecutionGuard(@Value("${ai-chat.concurrency.conversation-lock-timeout-ms:0}") long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public <T> CompletableFuture<T> tryExecute(String conversationId, Supplier<CompletableFuture<T>> operation) {
        ConversationLock lock = conversationLocks.compute(conversationId, (k, existing) -> {
            ConversationLock entry = existing == null ? new ConversationLock() : existing;
            entry.references++;
            return entry;
        });
        if (!acquire(lock.semaphore)) {
            releaseReference(conversationId);
            return CompletableFuture.failedFuture(ConversationException.busy(conversationId));
        }
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            operation.get().whenComplete((val, err) -> {
                release(conversationId, lock);
                if (err == null) result.complete(val); else result.completeExceptionally(err);
            });
        } catch (Throwable t) {
            release(conversationId, lock);
            result.completeExceptionally(t);
        }
        return result;
    }

    private boolean acquire(Semaphore semaphore) {
        try { return timeoutMs <= 0 ? semaphore.tryAcquire() : semaphore.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    private void release(String conversationId, ConversationLock lock) {
        lock.semaphore.release();
        releaseReference(conversationId);
    }

    private void releaseReference(String conversationId) {
        conversationLocks.computeIfPresent(conversationId, (k, e) -> --e.references == 0 ? null : e);
    }

    private static final class ConversationLock {
        private final Semaphore semaphore = new Semaphore(1);
        private int references;
    }
}
