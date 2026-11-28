package org.hkijena.jipipe.launcher.commands;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts of the MCP exit waiter ({@link GuiCommand#exitAfterShutdown}): the exit
 * runs exactly once - after the shutdown task completed, after the bound expired on a
 * wedged task, or after the task failed - and never before the bound while the task is
 * still running. The field repro (#1376 slow MCP close) was the EDT waiting on this
 * wait; the waiter contract is what keeps a wedged shutdown from eating the exit.
 */
public class GuiCommandExitAfterShutdownTest {

    @Test
    public void exitsOnceAfterCompletedShutdown() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> shutdown = executor.submit(() -> {
            });
            AtomicInteger exits = new AtomicInteger();
            GuiCommand.exitAfterShutdown(shutdown, 5, exits::incrementAndGet);
            assertEquals(1, exits.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void exitsOnceWhenShutdownIsWedged() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> shutdown = executor.submit(() -> {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            AtomicInteger exits = new AtomicInteger();
            long start = System.nanoTime();
            GuiCommand.exitAfterShutdown(shutdown, 1, exits::incrementAndGet);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertEquals(1, exits.get());
            assertTrue(elapsedMs >= 900, "exit ran before the bound: " + elapsedMs + " ms");
            assertTrue(elapsedMs < 10_000, "exit waited far beyond the bound: " + elapsedMs + " ms");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void exitsOnceWhenShutdownFailed() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> shutdown = executor.submit(() -> {
                throw new IllegalStateException("wedged unregister");
            });
            AtomicInteger exits = new AtomicInteger();
            GuiCommand.exitAfterShutdown(shutdown, 5, exits::incrementAndGet);
            assertEquals(1, exits.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void interruptedWaiterStillExits() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> shutdown = executor.submit(() -> {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            AtomicInteger exits = new AtomicInteger();
            Thread waiter = new Thread(() -> GuiCommand.exitAfterShutdown(shutdown, 30, exits::incrementAndGet));
            waiter.start();
            Thread.sleep(200);
            waiter.interrupt();
            waiter.join(2000);
            assertEquals(1, exits.get(), "interrupted waiter must still exit");
        } finally {
            executor.shutdownNow();
        }
    }
}
