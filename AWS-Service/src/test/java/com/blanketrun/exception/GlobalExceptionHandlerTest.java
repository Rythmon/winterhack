package com.blanketrun.exception;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ThrowingTestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void mapsAllDomainAndUnexpectedExceptionsToSafeJsonResponses() throws Exception {
        mockMvc.perform(get("/test/bad-request"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("qty must be positive"))
                .andExpect(jsonPath("$.path").value("/test/bad-request"));

        mockMvc.perform(get("/test/forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/test/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mockMvc.perform(get("/test/insufficient-stock"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));

        mockMvc.perform(get("/test/invalid-state"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("INVALID_CLAIM_STATE"));

        mockMvc.perform(get("/test/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("An unexpected internal error occurred"))
                .andExpect(jsonPath("$.message", not(containsString("arn:aws:"))));

        mockMvc.perform(get("/test/aws-leak"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Request conflict"))
                .andExpect(jsonPath("$.message", not(containsString("arn:aws:"))));
    }

    @RestController
    static class ThrowingTestController {

        @GetMapping("/test/bad-request")
        public void badRequest() {
            throw new IllegalArgumentException("qty must be positive");
        }

        @GetMapping("/test/forbidden")
        public void forbidden() {
            throw new ClaimOwnershipException("Volunteer does not own claim");
        }

        @GetMapping("/test/not-found")
        public void notFound() {
            throw new ResourceNotFoundException("Claim not found");
        }

        @GetMapping("/test/insufficient-stock")
        public void insufficientStock() {
            throw new InsufficientStockException("Insufficient available stock");
        }

        @GetMapping("/test/invalid-state")
        public void invalidState() {
            throw new InvalidClaimStateException("Only CLAIMED claims can be cancelled");
        }

        @GetMapping("/test/conflict")
        public void conflict() {
            throw new ConflictException("Stale expectedVersion");
        }

        @GetMapping("/test/unexpected")
        public void unexpected() {
            throw new RuntimeException("arn:aws:dynamodb:ap-southeast-2:902785551026:table/secret");
        }

        @GetMapping("/test/aws-leak")
        public void awsLeak() {
            throw new ConflictException(
                    "Service: DynamoDb, Status Code: 400, arn:aws:dynamodb:ap-southeast-2:123:table/x"
            );
        }
    }
}
