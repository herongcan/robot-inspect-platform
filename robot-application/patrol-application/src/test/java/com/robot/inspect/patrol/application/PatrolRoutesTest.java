package com.robot.inspect.patrol.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatrolRoutesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final PatrolRouteRepository repository = mock(PatrolRouteRepository.class);
    private final PatrolResources resources = mock(PatrolResources.class);
    private final PatrolRoutes routes = new PatrolRoutes(repository, resources);

    @Test
    void createRejectsDuplicatePointsBeforeOpeningTransaction() throws Exception {
        when(resources.get(PatrolResourceKind.MAP, null, "map-1")).thenReturn(Map.of("status", "ENABLED"));
        var body = json.readTree("""
                {"mapId":"map-1","routeName":"Main","pointIds":["point-1","point-1"]}
                """);

        var failure = assertThrows(ResponseStatusException.class, () -> routes.create(body));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, failure.getStatusCode());
        verify(resources).lock(PatrolResourceKind.MAP, "map-1");
        verifyNoInteractions(repository);
    }

    @Test
    void deleteReferencedRouteReturnsConflictWithoutDeleting() {
        when(repository.lockRoute("route-1")).thenReturn(true);
        when(repository.pointIds("route-1")).thenReturn(java.util.List.of());
        when(repository.find("route-1")).thenReturn(java.util.Optional.of(
                new PatrolRouteRepository.RouteRow("map-1", "Main", "ENABLED")));
        when(repository.hasReferences("route-1")).thenReturn(true);

        var failure = assertThrows(ResponseStatusException.class, () -> routes.delete("route-1"));

        assertEquals(HttpStatus.CONFLICT, failure.getStatusCode());
        verify(repository, never()).delete(anyString());
        verify(repository, never()).deletePoints(anyString());
    }
}
