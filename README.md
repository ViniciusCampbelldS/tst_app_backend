# MAR • Backend do aplicativo

API Java 17 / Spring Boot para o aplicativo MAR. Reutiliza a autenticação, as regras de acesso e os dados do Supabase pela API Java principal. Os perfis `field`, `rh` e `gerencia` acessam seu portal pessoal; `ADM` e `tst` usam as rotas administrativas, com as permissões verificadas novamente pela API principal. O perfil é verificado na API principal a cada operação. O serviço não precisa de credenciais do banco.

Execute `./mvnw spring-boot:run` ou `mvnw.cmd spring-boot:run` no Windows. A API móvel sobe em `http://localhost:8080/api`. Em produção, publique atrás de HTTPS. `MAR_UPSTREAM_URL` permite apontar para outra instalação HTTPS da API principal, e `PORT` configura a porta local.

Rotas sob `/api`: `POST /auth/login` (CPF e senha), `POST /auth/recuperar-senha` (e-mail), `GET /auth/me`, `POST /auth/logout`, `GET /portal/conformidade` (dados agregados), `GET /portal/epis`, `GET /portal/treinamentos`, `POST /portal/relatos`, `GET /portal/fichas-epi` e `GET /portal/fichas-epi/{id}`.

Para `ADM` e `tst`, `/api/admin/epis`, `/api/admin/funcionarios`, `/api/admin/nrs`, `/api/admin/cas` e `/api/admin/turmas` permitem consultas e operações de cadastro. As alterações, a entrega, a substituição, o descarte e a presença são encaminhados a rotas específicas da API principal, que continua validando regras de negócio e registrando o histórico. A edição dos dados de turma exige a versão da API principal que oferece `PUT /treinamentos/turmas/{id}`; turmas com presença registrada não podem ser editadas.

Para usar uma API principal local no mesmo computador, rode-a em outra porta e defina `MAR_UPSTREAM_URL=http://127.0.0.1:8081` no backend móvel. O aplicativo continua usando o backend móvel na porta 8080. A API principal precisa estar ligada ao ambiente onde a conta de funcionário foi cadastrada.

A API principal precisa oferecer o resumo de conformidade e o contrato atualizado de NRs e treinamentos. Ela deve ser atualizada antes deste backend. Nenhuma credencial de banco é necessária neste serviço.
