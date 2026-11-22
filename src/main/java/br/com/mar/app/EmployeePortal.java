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
        requireEmployee(user);
        return Map.of("access_token", token, "nome", user.path("nome").asText(), "permissoes", "field");
    }

    @PostMapping("/auth/recuperar-senha")
    JsonNode recuperar(@Valid @RequestBody Recovery recovery) {
        var response = request(HttpMethod.POST, "/auth/recuperar-senha", null, recovery, JsonNode.class);
        if (response == null || !response.path("mensagem").isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
        return response;
    }

    @GetMapping("/auth/me")
    Map<String, String> me(@RequestHeader(value = "Authorization", required = false) String authorization) {
        var employee = employee(authorization);
        return Map.of("nome", employee.path("nome").asText(), "permissoes", "field");
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        employee(authorization);
        request(HttpMethod.POST, "/auth/logout", authorization, null, Void.class);
    }

    @GetMapping("/portal/epis")
    JsonNode epis(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return records("/portal/epis", authorization);
    }

    @GetMapping("/portal/treinamentos")
    JsonNode treinamentos(@RequestHeader(value = "Authorization", required = false) String authorization) {
        return records("/portal/treinamentos", authorization);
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

    private JsonNode employee(String authorization) {
        if (authorization == null || !authorization.matches("Bearer [A-Za-z0-9_.~-]{1,8192}")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        var user = request(HttpMethod.GET, "/auth/me", authorization, null, JsonNode.class);
        requireEmployee(user);
        return user;
    }

    private void requireEmployee(JsonNode user) {
        if (user == null || !"field".equals(user.path("permissoes").asText())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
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
