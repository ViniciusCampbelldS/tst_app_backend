# MAR • Backend do aplicativo

API Java 17 / Spring Boot para o portal do funcionário. Reutiliza a autenticação, as regras de acesso e os dados do Supabase pela API Java existente. Valida o perfil `field` em cada operação e usa as verificações de propriedade da API existente. O serviço não precisa de credenciais do banco.

Execute `./mvnw spring-boot:run` ou `mvnw.cmd spring-boot:run` no Windows. A API móvel sobe em `http://localhost:8080/api`. Em produção, publique atrás de HTTPS. `MAR_UPSTREAM_URL` permite apontar para outra instalação HTTPS da API principal, e `PORT` configura a porta local.

Rotas sob `/api`: `POST /auth/login` (CPF e senha), `POST /auth/recuperar-senha` (e-mail), `GET /auth/me`, `POST /auth/logout`, `GET /portal/epis`, `GET /portal/treinamentos`, `POST /portal/relatos`, `GET /portal/fichas-epi` e `GET /portal/fichas-epi/{id}`.

Para usar uma API principal local no mesmo computador, rode-a em outra porta e defina `MAR_UPSTREAM_URL=http://127.0.0.1:8081` no backend móvel. O aplicativo continua usando o backend móvel na porta 8080. A API principal precisa estar ligada ao ambiente onde a conta de funcionário foi cadastrada.
