package br.com.mar.app;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class EmployeePortal {
    private final RestClient upstream;

    EmployeePortal(RestClient.Builder builder, @Value("${mar.upstream-url}") URI baseUrl) {
        String host = baseUrl.getHost();
        boolean localHttp = "http".equalsIgnoreCase(baseUrl.getScheme())
                && ("127.0.0.1".equals(host) || "[::1]".equals(host));
        if (!("https".equalsIgnoreCase(baseUrl.getScheme()) || localHttp) || host == null
                || baseUrl.getUserInfo() != null || baseUrl.getQuery() != null || baseUrl.getFragment() != null) {
            throw new IllegalArgumentException("MAR_UPSTREAM_URL deve usar HTTPS ou HTTP em loopback");
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10)).build());
        factory.setReadTimeout(Duration.ofSeconds(65));
        upstream = builder.baseUrl(baseUrl.toString()).requestFactory(factory).build();
    }

    record Login(@NotBlank @Pattern(regexp = "[0-9]{11}|[0-9]{3}\\.[0-9]{3}\\.[0-9]{3}-[0-9]{2}") String cpf,
                 @NotBlank @Size(max = 72) String senha) {}
    record Recovery(@NotBlank @Email @Size(max = 254) String email) {}
    record Relato(@NotNull @Positive Long epiId, @NotBlank @Size(max = 100) String situacao,
                  @Size(max = 4000) String comentario) {}

    @PostMapping("/auth/login")
    Map<String, String> login(@Valid @RequestBody Login login) {
        // A API principal usa a chave histórica "email" também para CPF.
        var credentials = Map.of("email", login.cpf().replaceAll("[.-]", ""), "senha", login.senha());
        var response = request(HttpMethod.POST, "/auth/login", null, credentials, JsonNode.class);
        var token = response == null ? "" : response.path("access_token").asText();
        if (token.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        var user = response.hasNonNull("permissoes") && response.hasNonNull("nome")
                ? response : employee("Bearer " + token);
        requireAllowedRole(user);
        return Map.of("access_token", token, "nome", user.path("nome").asText(), "permissoes", user.path("permissoes").asText());
    }

    @PostMapping("/auth/recuperar-senha")
    JsonNode recuperar(@Valid @RequestBody Recovery recovery) {
        var response = request(HttpMethod.POST, "/auth/recuperar-senha", null, recovery, JsonNode.class);
        if (response == null || !response.path("mensagem").isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
        return response;
    }

    @GetMapping("/warmup")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void warmUp() {
        request(HttpMethod.GET, "/health", null, null, Void.class);
    }

    @GetMapping("/auth/me")
    Map<String, String> me(@RequestHeader(value = "Authorization", required = false) String authorization) {
        var user = authenticated(authorization);
        return Map.of("nome", user.path("nome").asText(), "permissoes", user.path("permissoes").asText());
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        authenticated(authorization);
        request(HttpMethod.POST, "/auth/logout", authorization, null, Void.class);
    }

    @GetMapping("/portal/conformidade")
    JsonNode conformidade(@RequestHeader(value = "Authorization", required = false) String authorization) {
        authenticated(authorization);
        var result = request(HttpMethod.GET, "/portal/conformidade", authorization, null, JsonNode.class);
        if (result == null || !result.isObject() || !result.path("epis").isObject() || !result.path("treinamentos").isObject()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        return result;
    }

    @GetMapping("/portal/situacoes-treinamentos")
    JsonNode situacoesTreinamento(@RequestParam(defaultValue="false") boolean todos, @RequestHeader(value="Authorization", required=false) String authorization) {
        if (todos) administrator(authorization); else authenticated(authorization);
        var body=request(HttpMethod.GET, "/portal/situacoes-treinamentos?todos=" + todos, authorization, null, JsonNode.class);
        if (body==null || !body.isArray()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        return body;
    }

    @GetMapping("/portal/epis")
    JsonNode epis(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return records("/portal/epis", authorization);
    }

    @GetMapping("/portal/historico")
    JsonNode historicoPessoal(
            @RequestParam(defaultValue = "0") int pagina,
            @RequestParam(defaultValue = "20") int tamanho,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        authenticated(authorization);
        return request(HttpMethod.GET, "/portal/historico?" + paginacaoHistorico(pagina, tamanho),
                authorization, null, JsonNode.class);
    }

    @GetMapping("/admin/historico")
    JsonNode historico(
            @RequestParam String area,
            @RequestParam(defaultValue = "0") int pagina,
            @RequestParam(defaultValue = "20") int tamanho,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (!java.util.Set.of("EPI", "NR", "TREINAMENTO", "TURMA").contains(area)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return request(HttpMethod.GET, "/historico?areaDoSite=" + area + "&" + paginacaoHistorico(pagina, tamanho),
                authorization, null, JsonNode.class);
    }

    private String paginacaoHistorico(int pagina, int tamanho) {
        if (pagina < 0 || !java.util.Set.of(20, 50, 100).contains(tamanho)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return "pagina=" + pagina + "&tamanho=" + tamanho;
    }

    @GetMapping("/portal/treinamentos")
    JsonNode treinamentos(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return records("/portal/treinamentos", authorization);
    }

    @GetMapping("/portal/meus-treinamentos")
    JsonNode meusTreinamentos(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return records("/portal/meus-treinamentos", authorization);
    }

    @GetMapping("/portal/fichas-epi")
    JsonNode fichas(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return records("/portal/fichas-epi", authorization);
    }

    @GetMapping(value = "/portal/fichas-epi/{id}", produces = MediaType.APPLICATION_PDF_VALUE)
    ResponseEntity<byte[]> ficha(@PathVariable long id,
                                  @RequestHeader(value = "Authorization", required = false) String authorization) {
        if (id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        employee(authorization);
        byte[] pdf = request(HttpMethod.GET, "/portal/fichas-epi/" + id, authorization, null, byte[].class);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore()).body(pdf);
    }

    @PostMapping("/portal/relatos")
    @ResponseStatus(HttpStatus.CREATED)
    void relato(@Valid @RequestBody Relato relato,
                @RequestHeader(value = "Authorization", required = false) String authorization) {
        employee(authorization);
        request(HttpMethod.POST, "/portal/relatos", authorization, relato, Void.class);
    }

    private JsonNode records(String path, String authorization) {
        employee(authorization);
        var body = request(HttpMethod.GET, path, authorization, null, JsonNode.class);
        if (body == null || !body.isArray()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        return body;
    }

    private JsonNode authenticated(String authorization) {
        if (authorization == null || !authorization.matches("Bearer [A-Za-z0-9_.~-]{1,8192}")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        var user = request(HttpMethod.GET, "/auth/me", authorization, null, JsonNode.class);
        requireAllowedRole(user);
        return user;
    }

    private JsonNode employee(String authorization) {
        var user = authenticated(authorization);

        return user;
    }

    private void requireAllowedRole(JsonNode user) {
        if (user == null || !java.util.Set.of("field", "rh", "gerencia", "tst", "ADM").contains(user.path("permissoes").asText())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private void administrator(String authorization) {
        if (!java.util.Set.of("ADM", "tst").contains(authenticated(authorization).path("permissoes").asText())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private static final Map<String, String> ADMIN_RESOURCES = Map.of(
            "epis", "/epis", "funcionarios", "/funcionarios", "nrs", "/nrs", "turmas", "/treinamentos/turmas", "cas", "/dias-notificacao-epis");

    @GetMapping("/admin/epis/disponiveis")
    JsonNode adminAvailableEpis(@RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        var result = request(HttpMethod.GET, "/epis/disponiveis", authorization, null, JsonNode.class);
        if (result == null || !result.isArray()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        return result;
    }

    @PostMapping(value = "/admin/entregas", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<JsonNode> adminDelivery(@RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        return ResponseEntity.status(HttpStatus.CREATED).body(request(HttpMethod.POST, "/entregas-epis", authorization, body, JsonNode.class));
    }

    @PostMapping(value = "/admin/entregas", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<JsonNode> adminDeliveryWithFile(@RequestPart("entrega") JsonNode entrega,
            @RequestPart("ficha") org.springframework.web.multipart.MultipartFile ficha,
            @RequestHeader(value = "Authorization", required = false) String authorization) throws java.io.IOException {
        administrator(authorization);
        if (ficha.isEmpty() || ficha.getSize() > 5L * 1024 * 1024) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        var filename = ficha.getOriginalFilename();
        if (filename == null || !filename.matches("[^/\\\\\\r\\n]{1,250}\\.pdf")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var resource = new org.springframework.core.io.ByteArrayResource(ficha.getBytes()) {
            @Override public String getFilename() { return filename; }
        };
        var jsonHeaders = new HttpHeaders();
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        var pdfHeaders = new HttpHeaders();
        pdfHeaders.setContentType(MediaType.APPLICATION_PDF);
        var parts = new org.springframework.util.LinkedMultiValueMap<String, Object>();
        parts.add("entrega", new HttpEntity<>(entrega, jsonHeaders));
        parts.add("ficha", new HttpEntity<>(resource, pdfHeaders));
        try {
            var result = upstream.post().uri("/entregas-epis").header(HttpHeaders.AUTHORIZATION, authorization)
                    .contentType(MediaType.MULTIPART_FORM_DATA).body(parts).retrieve().body(JsonNode.class);
            return ResponseEntity.status(HttpStatus.CREATED).body(result);
        } catch (RestClientResponseException error) {
            throw new ResponseStatusException(error.getStatusCode().is4xxClientError() ? error.getStatusCode() : HttpStatus.BAD_GATEWAY);
        } catch (ResourceAccessException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RestClientException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
    }

    @PostMapping("/admin/epis/{id}/{operation}")
    JsonNode adminEpiOperation(@PathVariable long id, @PathVariable String operation, @RequestBody JsonNode body,
                               @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (id <= 0 || !java.util.Set.of("descarte", "substituicao").contains(operation)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return request(HttpMethod.POST, "/epis/" + id + "/" + operation, authorization, body, JsonNode.class);
    }

    @GetMapping("/admin/{resource}")
    JsonNode adminList(@PathVariable String resource, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        var path = ADMIN_RESOURCES.get(resource);
        if (path == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var result = request(HttpMethod.GET, path, authorization, null, JsonNode.class);
        if (result == null || !result.isArray()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        return result;
    }

    @PostMapping("/admin/epis/bulk")
    ResponseEntity<JsonNode> criarEpisEmLote(
            @RequestBody JsonNode body,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        var epis = body.path("epis");
        if (!epis.isArray() || epis.isEmpty() || epis.size() > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(request(HttpMethod.POST, "/epis/bulk", authorization, body, JsonNode.class));
    }

    @PostMapping("/admin/{resource}")
    ResponseEntity<JsonNode> adminCreate(@PathVariable String resource, @RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        var path = ADMIN_RESOURCES.get(resource);
        if (path == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.status(HttpStatus.CREATED).body(request(HttpMethod.POST, path, authorization, body, JsonNode.class));
    }

    @PutMapping("/admin/{resource}/{id}")
    JsonNode adminUpdate(@PathVariable String resource, @PathVariable long id, @RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (id < 0 || !java.util.Set.of("epis", "funcionarios", "nrs", "turmas", "cas").contains(resource)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return request(HttpMethod.PUT, ADMIN_RESOURCES.get(resource) + "/" + id, authorization, body, JsonNode.class);
    }

    @GetMapping("/admin/nrs/{id}/funcionarios")
    JsonNode adminNrFuncionarios(@PathVariable long id, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return request(HttpMethod.GET, "/nrs/" + id + "/funcionarios", authorization, null, JsonNode.class);
    }

    @PutMapping("/admin/nrs/{id}/funcionarios")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void adminSalvarNrFuncionarios(@PathVariable long id, @RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        request(HttpMethod.PUT, "/nrs/" + id + "/funcionarios", authorization, body, Void.class);
    }

    @PatchMapping("/admin/funcionarios/{id}/situacao")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void adminSituacao(@PathVariable long id, @RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        if (!"ADM".equals(authenticated(authorization).path("permissoes").asText())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        request(HttpMethod.PATCH, "/funcionarios/" + id, authorization, body, Void.class);
    }

    @DeleteMapping("/admin/funcionarios/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void adminExcluirFuncionario(@PathVariable long id, @RequestHeader(value = "Authorization", required = false) String authorization) {
        if (!"ADM".equals(authenticated(authorization).path("permissoes").asText())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        request(HttpMethod.DELETE, "/funcionarios/" + id, authorization, null, Void.class);
    }
    @DeleteMapping("/admin/nrs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void adminDeleteNr(@PathVariable long id, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (id < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        request(HttpMethod.DELETE, "/nrs/" + id, authorization, null, Void.class);
    }

    @PostMapping("/admin/funcionarios/{id}/senha")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void adminPassword(@PathVariable long id, @RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        request(HttpMethod.POST, "/funcionarios/" + id + "/senha", authorization, body, Void.class);
    }

    @PutMapping("/admin/turmas/{turmaId}/participantes")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void adminParticipantes(@PathVariable long turmaId, @RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (turmaId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        request(HttpMethod.PUT, "/treinamentos/turmas/" + turmaId + "/participantes", authorization, body, Void.class);
    }

    @PatchMapping("/admin/turmas/{turmaId}/participantes/{funcionarioId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void adminPresence(@PathVariable long turmaId, @PathVariable long funcionarioId, @RequestBody JsonNode body, @RequestHeader(value = "Authorization", required = false) String authorization) {
        administrator(authorization);
        if (turmaId <= 0 || funcionarioId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        request(HttpMethod.PATCH, "/treinamentos/turmas/" + turmaId + "/participantes/" + funcionarioId, authorization, body, Void.class);
    }

    private <T> T request(HttpMethod method, String path, String authorization, Object body, Class<T> type) {
        try {
            var request = upstream.method(method).uri(path);
            if (authorization != null) request.header(HttpHeaders.AUTHORIZATION, authorization);
            if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(body);
            return request.retrieve().body(type);
        } catch (RestClientResponseException error) {
            var status = error.getStatusCode();
            throw new ResponseStatusException(status.is4xxClientError() ? status : HttpStatus.BAD_GATEWAY);
        } catch (ResourceAccessException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RestClientException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
    }
}
