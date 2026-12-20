package com.blanketrun.service;

import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.RequestStatus;
import com.blanketrun.model.ShelterRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UrgencyPolicyEngineTest {

    private final UrgencyPolicyEngine engine = UrgencyPolicyEngine.defaultEngine();

    @Test
    void capsAndSmallFloor_matchPythonPolicyTable() {
        assertThat(UrgencyPolicyEngine.maxHubDrawQty(100, 1)).isEqualTo(70);
        assertThat(UrgencyPolicyEngine.maxHubDrawQty(100, 2)).isEqualTo(80);
        assertThat(UrgencyPolicyEngine.maxHubDrawQty(100, 3)).isEqualTo(90);

        assertThat(UrgencyPolicyEngine.maxHoldDemandQty(100, 1)).isEqualTo(60);
        assertThat(UrgencyPolicyEngine.maxHoldDemandQty(100, 2)).isEqualTo(70);
        assertThat(UrgencyPolicyEngine.maxHoldDemandQty(100, 3)).isEqualTo(80);

        // Small-count floor (1..3 units never stall to 0)
        assertThat(UrgencyPolicyEngine.maxHubDrawQty(1, 1)).isEqualTo(1);
        assertThat(UrgencyPolicyEngine.maxHoldDemandQty(1, 1)).isEqualTo(1);

        // min(Rule 1, Rule 2): abundant stock never bypasses Rule 2 demand cap
        assertThat(UrgencyPolicyEngine.computeCappedAllocation(1000, 20, 2, 0, 1000)).isEqualTo(14);
        // Legacy urgency 4/5 clamps to Level 3
        assertThat(UrgencyPolicyEngine.normalizeUrgency(5)).isEqualTo(3);
    }

    @Test
    void rule3_separatesStatusesAndBypassesLevel3() {
        long now = 2_000_000L;
        Claim expired = claim(ClaimStatus.EXPIRED, now - 100);
        Claim cancelled = claim(ClaimStatus.CANCELLED, now - 100);
        Claim hold = claim(ClaimStatus.HOLD, null);
        Claim claimed = claim(ClaimStatus.CLAIMED, null);
        Claim pickedUp = claim(ClaimStatus.PICKED_UP, null);

        // EXPIRED/CANCELLED ignored; 3 active claims hit default cap M=3
        var l2 = engine.evaluateVolunteerEligibility(2, List.of(expired, cancelled, hold, claimed, pickedUp), now);
        assertThat(l2.eligible()).isFalse();
        assertThat(l2.activeOrdersCount()).isEqualTo(3);
        assertThat(l2.reason()).isEqualTo("VOLUNTEER_CAP_REACHED");

        // Level 3 bypasses Rule 3
        var l3 = engine.evaluateVolunteerEligibility(3, List.of(hold, claimed, pickedUp), now);
        assertThat(l3.eligible()).isTrue();
        assertThat(l3.bypassed()).isTrue();

        // Only DELIVERED triggers cooldown
        Claim delivered = claim(ClaimStatus.DELIVERED, now - 3600);
        var cooldown = engine.evaluateVolunteerEligibility(1, List.of(delivered), now);
        assertThat(cooldown.eligible()).isFalse();
        assertThat(cooldown.inCooldown()).isTrue();
        assertThat(cooldown.reason()).isEqualTo("VOLUNTEER_IN_COOLDOWN");
    }

    @Test
    void autoCapturePlan_routesAllToAvailableWhenDisabledAndPrioritizesLevel3WhenEnabled() {
        ShelterRequest l1 = req("sh-l1", 20, "2026-12-19T05:00:00Z");
        ShelterRequest l3 = req("sh-l3", 20, "2026-12-19T06:00:00Z");
        var candidates = List.of(
                new UrgencyPolicyEngine.AutoCaptureCandidate(l1, 1),
                new UrgencyPolicyEngine.AutoCaptureCandidate(l3, 3));

        var disabled = engine.planDonationAutoCapture(25, "BLANKET", candidates, 1000L, false, 0);
        assertThat(disabled.capturedTotal()).isZero();
        assertThat(disabled.routedToAvailable()).isEqualTo(25);

        var enabled = engine.planDonationAutoCapture(25, "BLANKET", candidates, 1000L, true, 0);
        assertThat(enabled.captures()).isNotEmpty();
        assertThat(enabled.captures().get(0).shelterId()).isEqualTo("sh-l3");
        assertThat(enabled.captures().get(0).captureQty()).isEqualTo(16); // floor(20 * 0.80)
        assertThat(enabled.capturedTotal() + enabled.routedToAvailable()).isEqualTo(25);
    }

    private static Claim claim(ClaimStatus status, Long deliveredAtEpoch) {
        Claim c = new Claim();
        c.setStatus(status);
        c.setDeliveredAtEpoch(deliveredAtEpoch);
        return c;
    }

    private static ShelterRequest req(String shelterId, int needed, String updatedAt) {
        ShelterRequest r = new ShelterRequest();
        r.setShelterId(shelterId);
        r.setItemType(ItemType.BLANKET);
        r.setNeeded(needed);
        r.setInTransit(0);
        r.setFulfilled(0);
        r.setRemainingNeed(needed);
        r.setStatus(RequestStatus.OPEN);
        r.setUpdatedAt(updatedAt);
        return r;
    }
}
