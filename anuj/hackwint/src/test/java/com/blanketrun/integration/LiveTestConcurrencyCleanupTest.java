package com.blanketrun.integration;

import com.blanketrun.model.CollectionPoint;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.InventoryRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for concurrency executor shutdown and guarded manifest cleanup in
 * {@link LiveTestDataManifest}.
 */
class LiveTestConcurrencyCleanupTest {

    private LiveTestDataManifest newManifest(CollectionPointRepository cpRepo) {
        when(cpRepo.findById(anyString())).thenReturn(Optional.empty());
        when(cpRepo.save(any(CollectionPoint.class))).thenAnswer(inv -> inv.getArgument(0));
        return new LiveTestDataManifest(
                cpRepo,
                mock(InventoryRepository.class),
                mock(ShelterRepository.class),
                mock(ShelterRequestRepository.class),
                mock(ClaimRepository.class),
                mock(StockLedgerRepository.class)
        );
    }

    @Test
    void workerTerminationIsAwaitedBeforeManifestCleanupRuns() throws Exception {
        CollectionPointRepository cpRepo = mock(CollectionPointRepository.class);
        LiveTestDataManifest manifest = newManifest(cpRepo);
        CollectionPoint cp = manifest.createCollectionPoint("term-ok");

        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean workerFinished = new AtomicBoolean(false);
        Future<?> future = pool.submit(() -> {
            started.countDown();
            try {
                Thread.sleep(150);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                workerFinished.set(true);
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));

        boolean terminated = LiveTestDataManifest.shutdownAndAwaitTermination(
                pool, List.of(future), 2, TimeUnit.SECONDS
        );
        assertTrue(terminated);
        assertTrue(workerFinished.get(), "Worker must finish before cleanup runs");

        LiveTestDataManifest.cleanupIfWorkersTerminated(manifest, true);
        verify(cpRepo).deleteByIdForTest(cp.getCpId());
    }

    @Test
    void cleanupIsSkippedWhenWorkerFailsToTerminateWithinTimeout() throws Exception {
        CollectionPointRepository cpRepo = mock(CollectionPointRepository.class);
        LiveTestDataManifest manifest = newManifest(cpRepo);
        manifest.createCollectionPoint("term-timeout");

        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> stuckFuture = pool.submit(() -> {
                started.countDown();
                while (release.getCount() > 0) {
                    try {
                        release.await(10, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        // Intentionally ignore interrupts until release latch opens
                    }
                }
                return null;
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));

            boolean terminated = LiveTestDataManifest.shutdownAndAwaitTermination(
                    pool, List.of(stuckFuture), 80, TimeUnit.MILLISECONDS
            );
            assertFalse(terminated, "Expected timeout when worker ignores interruption");

            assertThrows(IllegalStateException.class, () ->
                    LiveTestDataManifest.cleanupIfWorkersTerminated(manifest, false)
            );
            verify(cpRepo, never()).deleteByIdForTest(anyString());
        } finally {
            release.countDown();
            pool.shutdownNow();
            pool.awaitTermination(2, TimeUnit.SECONDS);
        }
    }
}
