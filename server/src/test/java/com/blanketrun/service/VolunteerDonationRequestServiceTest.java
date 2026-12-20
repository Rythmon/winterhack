package com.blanketrun.service;

import com.blanketrun.dto.CreateVolunteerDonationRequest;
import com.blanketrun.dto.VolunteerDonationRequestResponse;
import com.blanketrun.exception.ForbiddenException;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.VolunteerDonationRequest;
import com.blanketrun.repository.VolunteerDonationRequestRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VolunteerDonationRequestServiceTest {

    @Test
    void createsPersistedRequestAndEnforcesManagerDecision() {
        VolunteerDonationRequestRepository repo = mock(VolunteerDonationRequestRepository.class);
        VolunteerDonationRequestService svc = new VolunteerDonationRequestService(repo);

        VolunteerDonationRequestResponse created = svc.create(
                new CreateVolunteerDonationRequest("Civil Lines", ItemType.BLANKET, 20, "Urgent winter drive", 25.45, 81.83),
                "vol-1",
                "Asha"
        );
        assertEquals("PENDING", created.status());
        assertEquals(0, created.donated());
        assertEquals("Asha", created.volunteer().name());

        ArgumentCaptor<VolunteerDonationRequest> captor = ArgumentCaptor.forClass(VolunteerDonationRequest.class);
        verify(repo).create(captor.capture());
        assertEquals("vol-1", captor.getValue().getVolunteerId());

        assertThrows(ForbiddenException.class,
                () -> svc.decide(created.id(), "APPROVE", "vol-1", "VOLUNTEER"));

        VolunteerDonationRequest approvedEntity = captor.getValue();
        approvedEntity.setStatus("APPROVED");
        when(repo.decide(eq(created.id()), eq("APPROVED"), eq("mgr-1"), anyString()))
                .thenReturn(approvedEntity);

        VolunteerDonationRequestResponse approved = svc.decide(created.id(), "APPROVE", "mgr-1", "INVENTORY_MANAGER");
        assertEquals("APPROVED", approved.status());

        when(repo.findByStatus("APPROVED")).thenReturn(List.of(approvedEntity));
        List<VolunteerDonationRequestResponse> nearby = svc.getNearbyApproved(25.45, 81.83, 10.0);
        assertEquals(1, nearby.size());
        assertEquals(0.0, nearby.get(0).distanceKm());

        svc.recordDonation(created.id(), 20);
        verify(repo).recordDonation(eq(created.id()), eq(20), anyString());
    }
}
