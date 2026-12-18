package com.blanketrun.integration;

import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.Shelter;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.InventoryRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Generates collision-free test IDs for a single live DynamoDB integration test run,
 * verifies those IDs do not already exist before writing, and maintains an exact
 * manifest of created keys so cleanup deletes only records created by this run.
 */
public class LiveTestDataManifest {

    private final String runPrefix;
    private final CollectionPointRepository collectionPointRepository;
    private final InventoryRepository inventoryRepository;
    private final ShelterRepository shelterRepository;
    private final ShelterRequestRepository shelterRequestRepository;
    private final ClaimRepository claimRepository;
    private final StockLedgerRepository stockLedgerRepository;

    private final Set<String> createdCpIds = new LinkedHashSet<>();
    private final Set<String> createdStockKeys = new LinkedHashSet<>();
    private final Set<String> createdShelterIds = new LinkedHashSet<>();
    private final Set<String> createdShelterRequestKeys = new LinkedHashSet<>();
    private final Set<String> createdClaimIds = new LinkedHashSet<>();
    private final Set<String> createdLedgerKeys = new LinkedHashSet<>();

    public LiveTestDataManifest(
            CollectionPointRepository collectionPointRepository,
            InventoryRepository inventoryRepository,
            ShelterRepository shelterRepository,
            ShelterRequestRepository shelterRequestRepository,
            ClaimRepository claimRepository,
            StockLedgerRepository stockLedgerRepository) {
        this.runPrefix = "it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        this.collectionPointRepository = collectionPointRepository;
        this.inventoryRepository = inventoryRepository;
        this.shelterRepository = shelterRepository;
        this.shelterRequestRepository = shelterRequestRepository;
        this.claimRepository = claimRepository;
        this.stockLedgerRepository = stockLedgerRepository;
    }

    public String uniqueCpId(String suffix) {
        String cpId = runPrefix + "-cp-" + suffix;
        assertTrue(collectionPointRepository.findById(cpId).isEmpty(),
                "Generated cpId already exists in DynamoDB: " + cpId);
        return cpId;
    }

    public String uniqueShelterId(String suffix) {
        String shelterId = runPrefix + "-sh-" + suffix;
        assertTrue(shelterRepository.findById(shelterId).isEmpty(),
                "Generated shelterId already exists in DynamoDB: " + shelterId);
        return shelterId;
    }

    public String uniqueVolunteerId(String suffix) {
        return runPrefix + "-vol-" + suffix;
    }

    public String uniqueEventId(String suffix) {
        return runPrefix + "-evt-" + suffix;
    }

    public String uniqueIdempotencyKey(String suffix) {
        return runPrefix + "-idem-" + suffix;
    }

    public void assertStockDoesNotExist(String cpId, String itemType) {
        assertTrue(inventoryRepository.findById(cpId, itemType).isEmpty(),
                "Generated stock item already exists: " + cpId + "/" + itemType);
    }

    public void assertShelterRequestDoesNotExist(String shelterId, String itemType) {
        assertTrue(shelterRequestRepository.findById(shelterId, itemType).isEmpty(),
                "Generated shelter request already exists: " + shelterId + "/" + itemType);
    }

    public CollectionPoint createCollectionPoint(String suffix) {
        String cpId = uniqueCpId(suffix);
        CollectionPoint cp = new CollectionPoint();
        cp.setCpId(cpId);
        cp.setName("Integration Test CP " + suffix);
        cp.setLat(-33.8688);
        cp.setLng(151.2093);
        cp.setAddress("Test Address " + suffix);
        cp.setCoordinatorId(runPrefix + "-coord");
        cp.setActive(true);
        cp.setCreatedAt(Instant.now().toString());
        CollectionPoint saved = collectionPointRepository.save(cp);
        createdCpIds.add(cpId);
        return saved;
    }

    public Shelter createShelter(String suffix) {
        String shelterId = uniqueShelterId(suffix);
        Shelter shelter = new Shelter();
        shelter.setShelterId(shelterId);
        shelter.setName("Integration Test Shelter " + suffix);
        shelter.setLat(-33.8700);
        shelter.setLng(151.2100);
        shelter.setAddress("Test Shelter Address " + suffix);
        shelter.setContact("test-contact");
        shelter.setShelterUserId(runPrefix + "-shuser-" + suffix);
        shelter.setUrgency(3);
        shelter.setCreatedAt(Instant.now().toString());
        Shelter saved = shelterRepository.save(shelter);
        createdShelterIds.add(shelterId);
        return saved;
    }

    public void trackStock(String cpId, String itemType) {
        createdStockKeys.add(cpId + "|" + itemType);
    }

    public void trackShelterRequest(String shelterId, String itemType) {
        createdShelterRequestKeys.add(shelterId + "|" + itemType);
    }

    public void trackClaim(String claimId) {
        if (claimId != null && !claimId.isBlank()) {
            createdClaimIds.add(claimId);
        }
    }

    public void trackLedgerEvent(String cpId, String eventKey) {
        createdLedgerKeys.add(cpId + "|" + eventKey);
    }

    /**
     * Deletes ONLY the exact records tracked in this manifest.
     * Never scans or queries tables for cleanup.
     */
    public void cleanup() {
        for (String claimId : createdClaimIds) {
            claimRepository.deleteByIdForTest(claimId);
        }
        for (String key : createdLedgerKeys) {
            String[] parts = key.split("\\|", 2);
            stockLedgerRepository.deleteByIdForTest(parts[0], parts[1]);
        }
        for (String key : createdShelterRequestKeys) {
            String[] parts = key.split("\\|", 2);
            shelterRequestRepository.deleteByIdForTest(parts[0], parts[1]);
        }
        for (String key : createdStockKeys) {
            String[] parts = key.split("\\|", 2);
            inventoryRepository.deleteByIdForTest(parts[0], parts[1]);
        }
        for (String shelterId : createdShelterIds) {
            shelterRepository.deleteByIdForTest(shelterId);
        }
        for (String cpId : createdCpIds) {
            collectionPointRepository.deleteByIdForTest(cpId);
        }
    }

    /**
     * Cancels any unfinished futures, shuts down the executor, and awaits full termination.
     *
     * @return {@code true} if all worker threads terminated before the timeout; {@code false} otherwise
     */
    public static boolean shutdownAndAwaitTermination(
            ExecutorService pool,
            Collection<? extends Future<?>> futures,
            long timeout,
            TimeUnit unit) {
        if (futures != null) {
            for (Future<?> future : futures) {
                if (future != null && !future.isDone()) {
                    future.cancel(true);
                }
            }
        }
        pool.shutdownNow();
        try {
            return pool.awaitTermination(timeout, unit);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Runs {@link #cleanup()} only if all worker threads are confirmed terminated.
     * If workers may still be running, skips cleanup so isolated test records remain
     * untouched for manual inspection and throws an {@link IllegalStateException}.
     */
    public static void cleanupIfWorkersTerminated(LiveTestDataManifest manifest, boolean workersTerminated) {
        if (!workersTerminated) {
            throw new IllegalStateException(
                    "Skipping manifest cleanup because concurrent worker threads did not terminate within timeout"
            );
        }
        if (manifest != null) {
            manifest.cleanup();
        }
    }
}
