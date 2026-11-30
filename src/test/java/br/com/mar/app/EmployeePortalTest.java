package br.com.mar.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class EmployeePortalTest {
    private HttpServer server;
    private EmployeePortal portal;
    private final AtomicInteger adminCalls = new AtomicInteger();
    private String multipartBody;
    private String participantesBody;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var path = exchange.getRequestURI().getPath();
            var token = exchange.getRequestHeaders().getFirst("Authorization");
            String response;
            if (path.equals("/auth/login")) {
                response = "{\"access_token\":\"admin\",\"nome\":\"Administradora\",\"permissoes\":\"ADM\"}";
            } else if (path.equals("/auth/me")) {
                response = "{\"nome\":\"Teste\",\"permissoes\":\"" + ("Bearer admin".equals(token) ? "ADM" : "Bearer tst".equals(token) ? "tst" : "Bearer rh".equals(token) ? "rh" : "field") + "\"}";
            } else if (path.equals("/entregas-epis")) {
                multipartBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                response = "{\"id\":1}";
            } else if (path.equals("/treinamentos/turmas/7/participantes")) {
                participantesBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                response = "{}";
            } else if (path.equals("/epis")) {
                adminCalls.incrementAndGet();
                response = exchange.getRequestMethod().equals("GET") ? "[]" : "{\"id\":1}";
            } else if (path.equals("/portal/conformidade")) response = "{\"epis\":{\"total\":2},\"treinamentos\":{\"total\":1}}";
            else if (path.equals("/portal/epis")) response = "[{\"id\":9}]";
            else response = "[]";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        portal = new EmployeePortal(RestClient.builder(), URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    @AfterEach void tearDown() { server.stop(0); }

    @Test void employeeCannotAccessAdminEndpoints() {
        var error = assertThrows(ResponseStatusException.class, () -> portal.adminList("epis", "Bearer field"));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> portal.adminDelivery(json.createObjectNode(), "Bearer field")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> portal.adminEpiOperation(1, "descarte", json.createObjectNode(), "Bearer field")).getStatusCode());
        assertEquals(0, adminCalls.get());
        assertEquals(1, portal.epis("Bearer field").size());
    }

    @Test void adminCanReadAndCreateButNotReachArbitraryUpstreamPaths() throws Exception {
        assertTrue(portal.adminList("epis", "Bearer admin").isArray());
        assertEquals(HttpStatus.CREATED, portal.adminCreate("epis", json.readTree("{\"nome\":\"Teste\"}"), "Bearer admin").getStatusCode());
        assertEquals(2, adminCalls.get());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class, () -> portal.adminList("auth", "Bearer admin")).getStatusCode());
    }

    @Test void authorizationIsRequiredAndPersonalRoutesAreAvailableToAdmin() {
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class, () -> portal.adminList("epis", null)).getStatusCode());
        assertEquals(1, portal.epis("Bearer admin").size());
    }

    @Test void loginPreservesAdminRole() {
        var result = portal.login(new EmployeePortal.Login("12345678901", "teste"));
        assertEquals("ADM", result.get("permissoes"));
        assertEquals("admin", result.get("access_token"));
    }

    @Test void conformidadeAndRolesFollowWebScope() {
        assertEquals(2, portal.conformidade("Bearer field").path("epis").path("total").asInt());
        assertTrue(portal.conformidade("Bearer tst").isObject());
        assertTrue(portal.adminList("epis", "Bearer tst").isArray());
        assertEquals(1, portal.epis("Bearer rh").size());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> portal.adminList("epis", "Bearer rh")).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class, () -> portal.conformidade(null)).getStatusCode());
    }

    @Test void salvaTurmaCompletaApenasParaPerfisAutorizados() throws Exception {
        var body=json.readTree("{\"participantes\":[],\"original\":[],\"turma\":{\"nrId\":1,\"data\":\"2026-01-01\",\"horario\":\"08:00\"}}");
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,()->portal.adminParticipantes(7,body,"Bearer field")).getStatusCode());
        assertNull(participantesBody);
        portal.adminParticipantes(7,body,"Bearer admin");
        assertTrue(participantesBody.contains("participantes"));
        assertTrue(participantesBody.contains("turma"));
    }

    @Test void gerenciamentoDeNrEExclusaoRespeitamPermissoes() throws Exception {
        var body=json.readTree("{\"funcionarios\":[3],\"original\":[]}");
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,()->portal.adminNrFuncionarios(7,"Bearer field")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,()->portal.adminSalvarNrFuncionarios(7,body,"Bearer field")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,()->portal.adminExcluirFuncionario(3,"Bearer tst")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,()->portal.adminSituacao(3,body,"Bearer tst")).getStatusCode());
        assertTrue(portal.adminNrFuncionarios(7,"Bearer admin").isArray());
        portal.adminSalvarNrFuncionarios(7,body,"Bearer admin");
        portal.adminExcluirFuncionario(3,"Bearer admin");
        portal.adminSituacao(3,body,"Bearer admin");
    }
    @Test void adminDeliveryForwardsBothJsonAndPdf() throws Exception {
        var file = new MockMultipartFile("ficha", "ficha.pdf", "application/pdf", "%PDF-1.4 teste".getBytes(StandardCharsets.UTF_8));
        var body = json.readTree("{\"funcionarioId\":9,\"dataEntrega\":\"2026-01-01\",\"epiIds\":[3]}");
        assertEquals(HttpStatus.CREATED, portal.adminDeliveryWithFile(body, file, "Bearer admin").getStatusCode());
        assertTrue(multipartBody.contains("name=\"entrega\""));
        assertTrue(multipartBody.contains("name=\"ficha\""));
        assertTrue(multipartBody.contains("%PDF-1.4 teste"));
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> portal.adminDeliveryWithFile(body, file, "Bearer field")).getStatusCode());
    }
}
