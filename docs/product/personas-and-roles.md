# Personas, Papéis RBAC e Matriz de Permissões

Mapeamento entre as **personas de produto** ([conversational-agent.md](../prd/conversational-agent.md)) e os **papéis técnicos do JWT / usuários federados** aplicados por `SecurityConfig`, `JwtClaimExtractor` e `FederatedUserService` (`federated_users`, `V16`; constraint de aprovação `V17`). Novos logins via GitHub/Google recebem por padrão `department_id = 'TI'` e `ROLE_EMPLOYEE`, e alterações de `roles_csv` ou `active = false` entram em vigor imediatamente nas requisições seguintes.

---

## 1. Personas de Produto × Roles JWT

| Persona | Papel JWT (`ROLE_*`) | Objetivos principais | Limites e invariantes |
| :--- | :--- | :--- | :--- |
| **Colaborador de TI (Solicitante)** | *Qualquer JWT válido* *(ilustrativamente `ROLE_EMPLOYEE`, não exigido em `SecurityConfig`)* | Pedir equipamentos/licenças em linguagem natural ou formulário estruturado; consultar catálogo sanitizado (`RN-30`) e **próprios** pedidos/conversas. | Não aprova/rejeita pedidos (`403`); não acessa orçamento `CAPEX`/`OPEX`, estoque gerencial, fornecedores/cotações ou auditoria (`403` — `RN-28`); não altera cadastros (`403`); não acessa pedidos/conversas de terceiros (`404`/vazio). |
| **Coordenador de TI (Aprovador N0 / Liderança)** | `ROLE_IT_COORDINATOR` | Decidir pedidos `PENDING_APPROVAL` na faixa `IT_COORDINATOR` (`R$ 500,01..2.000,00`, `qty > 1` ou anti-split 24h > `R$ 500,00`); leitura global de pedidos, orçamento, estoque, fornecedores/catálogo e auditoria. | Não pode decidir o próprio pedido (`422 SOD_VIOLATION`); não pode decidir pedido `IT_MANAGER`/`IT_DIRECTOR` (`422 INSUFFICIENT_APPROVER_ROLE`); não altera fornecedores/catálogo/cotações (`403`). |
| **Gestor de TI (Aprovador N1)** | `ROLE_IT_MANAGER` | Decidir pedidos `PENDING_APPROVAL` até a faixa `IT_MANAGER` (`R$ 2.000,01..5.000,00` ou anti-split 24h > `R$ 2.000,00`, e herda `IT_COORDINATOR`). | Não pode decidir o próprio pedido (`422 SOD_VIOLATION`); não pode decidir pedido de `IT_DIRECTOR` (`422 INSUFFICIENT_APPROVER_ROLE`). |
| **Diretor de TI (Aprovador N2 / Admin)** | `ROLE_IT_DIRECTOR` | Decidir pedidos até `R$ 25.000,00` (herda `IT_COORDINATOR` e `IT_MANAGER`); homologar/bloquear fornecedores, cadastrar itens no catálogo e atualizar cotações. | Não pode decidir o próprio pedido (`422 SOD_VIOLATION`); não pode aprovar acima de `R$ 25.000,00` nem sem saldo. |
| **Administrador de Plataforma / Compras** | `ROLE_ADMIN` | Gerir cadastros mestres (fornecedores, catálogo, cotações) e consultar telemetria operacional (`/actuator/prometheus`, `/actuator/info`). | Sem permissão de aprovação humana salvo se também possuir `ROLE_IT_COORDINATOR`, `ROLE_IT_MANAGER` ou `ROLE_IT_DIRECTOR`. |
| **Operações / SRE** | `ROLE_OPS` | Monitorar métricas Prometheus e informações operacionais do serviço. | Acesso somente a `/actuator/prometheus` e `/actuator/info` (além de leituras autenticadas padrão). |
| **Sistema (Jobs internos)** | *Não-humano* (`system:budget-hold-expiration`, `system:conversation-expiration`) | Expirar reservas de *Budget Hold* vencidas e executar retenção/expurgo LGPD em 3 estágios (`P30D` + `P7D` + `P37D`). | Grava trilha imutável em `audit_logs`. |

---

## 2. Matriz de Permissões por Endpoint

| Endpoint / Ação | Público | Autenticado (`EMPLOYEE`) | `IT_COORDINATOR` | `IT_MANAGER` | `IT_DIRECTOR` | `ADMIN` | `OPS` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| Assets da UI (`/`, `/index.html`, `/styles/**`, `/js/**`) | Sim | Sim | Sim | Sim | Sim | Sim | Sim |
| `GET /api/auth/providers`, `POST /api/auth/logout`, `/oauth2/**`, `/login/oauth2/**` | Sim | Sim | Sim | Sim | Sim | Sim | Sim |
| `GET /api/auth/me` *(cookie `pa_session` ou `Authorization: Bearer`)* | Não (`401`) | Sim | Sim | Sim | Sim | Sim | Sim |
| `/actuator/health`, `/liveness`, `/readiness` | Sim | Sim | Sim | Sim | Sim | Sim | Sim |
| `/actuator/prometheus`, `/actuator/info` | Não (`401`) | Não (`403`) | Não (`403`) | Não (`403`) | Não (`403`) | Sim | Sim |
| `POST /api/orders`, `POST /api/agent/orders`, `/stream`, `/confirm` | Não (`401`) | Sim | Sim | Sim | Sim | Sim | Sim |
| `GET /api/orders`, `GET /api/orders/{id}` *(escopo por `jwt.sub`; `404` anti-IDOR)* | Não (`401`) | Próprios | Global | Global | Global | Global | Global |
| `GET` / `DELETE /api/agent/conversations/**` *(filtrado por `jwt.sub`)* | Não (`401`) | Próprias | Próprias | Próprias | Próprias | Próprias | Próprias |
| `POST /api/catalog/inclusion-requests`, `GET /api/catalog/inclusion-requests` | Não (`401`) | Próprias | Próprias | Próprias | Global | Global | Próprias |
| `POST /api/catalog/inclusion-requests/{id}/triage` | Não (`401`) | Não (`403`) | Não (`403`) | Não (`403`) | Sim | Sim | Não (`403`) |
| `POST /api/catalog/embeddings/reindex` | Não (`401`) | Não (`403`) | Não (`403`) | Não (`403`) | Sim | Sim | Não (`403`) |
| `GET /api/budgets?department=` *(restrito a privilegiados — `RN-28`)* | Não (`401`) | Não (`403`) | Global | Global | Global | Global | Global |
| `GET /api/audit`, `GET /api/audit/orders/{orderId}` *(restrito a privilegiados — `RN-28`)* | Não (`401`) | Não (`403`) | Global | Global | Global | Global | Global |
| `GET /api/inventory` *(restrito a privilegiados — `RN-28`)* | Não (`401`) | Não (`403`) | Sim | Sim | Sim | Sim | Sim |
| `GET /api/catalog` *(sanitizado para operacional — `RN-30`)* | Não (`401`) | Sanitizado | Completo | Completo | Completo | Completo | Completo |
| `GET /api/suppliers`, `/api/suppliers/{id}/quotes` *(restrito a privilegiados — `RN-28`)* | Não (`401`) | Não (`403`) | Sim | Sim | Sim | Sim | Sim |
| `POST /api/approvals/{orderId}/decision` | Não (`401`) | Não (`403`) | Sim *(até `IT_COORDINATOR` / N0)* | Sim *(até `IT_MANAGER` / N1)* | Sim *(N0, N1 e N2)* | Não (`403`) | Não (`403`) |
| `POST`/`PATCH` em `/api/suppliers/**` e `/api/catalog/**` | Não (`401`) | Não (`403`) | Não (`403`) | Não (`403`) | Sim | Sim | Não (`403`) |

## 3. Matriz de Permissões por View da UI (`src/main/resources/static/`)

| View (hash) | Público | Autenticado comum | `IT_COORDINATOR` | `IT_MANAGER` | `IT_DIRECTOR` | `ADMIN` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **Homepage (`#home`, default público)** | Sim | Sim | Sim | Sim | Sim | Sim |
| **Login SSO (`#login` — GitHub / Google)** | Sim | Redireciona | Redireciona | Redireciona | Redireciona | Redireciona |
| **Assistente IA (`#assistant`, default autenticado)** | Redireciona `#login` | Leitura + criação *(split-view 3 colunas)* | Leitura + criação | Leitura + criação | Leitura + criação | Leitura + criação |
| **Pedidos (`#orders`)** | Redireciona `#login` | Leitura + criação *(tabela 6 colunas + modal)* | Leitura + criação | Leitura + criação | Leitura + criação | Leitura + criação |
| **Aprovações (`#approvals`)** | Redireciona `#login` | Oculto / redireciona `#assistant` | Decidir faixa Coordenador (N0) | Decidir até N1 | Decidir N0, N1 e N2 | Somente aviso `403` no backend |
| **Orçamento & Estoque (`#resources`)** | Redireciona `#login` | Oculto / redireciona `#assistant` | Leitura | Leitura | Leitura | Leitura |
| **Fornecedores & Catálogo (`#suppliers`)** | Redireciona `#login` | Oculto / redireciona `#assistant` | Somente leitura *(botões ocultos na UX)* | Somente leitura | Leitura + mutação *(modais CRUD)* | Leitura + mutação *(modais CRUD)* |
| **Auditoria (`#audit`)** | Redireciona `#login` | Oculto / redireciona `#assistant` | Leitura | Leitura | Leitura | Leitura |

> **Regra de frontend:** a UI não armazena nem decodifica JWT no cliente (`HttpOnly` `pa_session`). Os metadados de sessão retornados por `GET /api/auth/me` (mantidos apenas em memória em `js/api.js`) servem **exclusivamente para UX** (exibir sessão, aviso de SoD e ocultar botões admin). Toda autorização real ocorre no backend via Spring Security, `FederatedUserService` e `service/`.
