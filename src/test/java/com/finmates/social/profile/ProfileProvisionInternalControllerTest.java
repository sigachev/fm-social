package com.finmates.social.profile;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProfileProvisionInternalControllerTest {

    private final ProfileInitializationService init = mock(ProfileInitializationService.class);
    private final ProfileProvisionInternalController controller = new ProfileProvisionInternalController(init);

    @Test
    void single_reportsCreated() {
        when(init.ensureProfileExists(7L, "Ann Lee", "ann", true)).thenReturn(true);
        var res = controller.provision(7L, new ProfileProvisionInternalController.ProvisionRequest("  Ann Lee ", "ann"));
        assertThat(res.getBody()).containsEntry("created", true).containsEntry("userId", 7L);
    }

    @Test
    void single_withoutBody_usesDefaultName() {
        controller.provision(7L, null);
        verify(init).ensureProfileExists(7L, null, null, true);
    }

    @Test
    void displayName_isCutToColumnWidth() {
        controller.provision(7L, new ProfileProvisionInternalController.ProvisionRequest("x".repeat(90), null));
        verify(init).ensureProfileExists(7L, "x".repeat(64), null, true);
    }

    @Test
    void batch_countsOnlyNewRows_andSkipsNullIds() {
        when(init.ensureProfileExists(1L, "a", null, true)).thenReturn(true);
        when(init.ensureProfileExists(2L, "b", null, true)).thenReturn(false);
        var res = controller.provisionBatch(Arrays.asList(
                new ProfileProvisionInternalController.ProvisionEntry(1L, "a", null),
                new ProfileProvisionInternalController.ProvisionEntry(2L, "b", null),
                new ProfileProvisionInternalController.ProvisionEntry(null, "c", null),
                null));
        assertThat(res.getBody()).containsEntry("created", 1).containsEntry("requested", 4);
        verify(init, never()).ensureProfileExists(eq(null), any(), any(), anyBoolean());
    }

    @Test
    void batch_rejectsTooMany() {
        var many = Collections.nCopies(ProfileProvisionInternalController.MAX_BATCH + 1,
                new ProfileProvisionInternalController.ProvisionEntry(1L, "a", null));
        assertThat(controller.provisionBatch(List.copyOf(many)).getStatusCode().value()).isEqualTo(400);
    }
}
