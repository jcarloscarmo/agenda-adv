# PRD & Plano de Arquitetura — Sistema Desktop JavaFX (Agenda & Credenciais Gov.br)

## 1. Visão Geral do Produto

O sistema **AgendaAdv Desktop** é uma aplicação **JavaFX 100% offline** projetada para escritórios de advocacia consultarem, auditarem, agendarem alertas, imprimirem fichas e gerenciarem com rapidez e segurança máxima os dados de clientes (Nome, CPF, Senha Gov.br, Observações, Página da Agenda Física, Última Visita e colunas customizáveis).

### Objetivos Principais
1. **Agilidade Operacional:** Localizar qualquer cliente por Nome ou CPF em milissegundos, copiar o CPF/Senha Gov.br, registrar/visualizar a **Última Visita**, agendar alertas com gatilho de data/hora, exportar para Excel ou imprimir a ficha do cliente com 1 clique.
2. **Confiabilidade & Auditoria Física (Carimbo Laranja -> Azul):** Sinalizar visualmente quais registros ainda possuem a leitura original automática (**Laranja**) e quais já foram editados/corrigidos pelo usuário após conferência na agenda física (**Azul**).
3. **Segurança em Camadas (Dupla Criptografia + Token Criptografado estilo Spring Web):**
   - **Criptografia do Banco + Criptografia dos Dados (AES-256-GCM):** Além do banco SQLite criptografado via SQLCipher (`<DB_MASTER_KEY>`), cada dado sensível das colunas (`CPF`, `Senha Gov`, `Nome`, `Campos Dinâmicos`, `Avisos`) é criptografado individualmente com **AES-256-GCM** antes de ir para o disco.
   - **Token de Validação Criptografado (JWT/JWE estilo APIs Spring Web):** Ao desbloquear o sistema na Splash Screen com a senha de acesso (`<APP_ACCESS_KEY>`), o motor de segurança emite um **Token Criptografado e Assinado (JWE/JWT)** validado a cada operação.
   - **Backup Automático Criptografado no Fechamento (com Barra de Progresso):** Snapshot criptografado gerado automaticamente toda vez que o sistema é fechado.
4. **Sistema de Atualização Contínua (GitHub Releases & Pacote Offline):**
   - Verificador integrado de novas versões publicadas no repositório oficial (`jcarloscarmo/agenda-adv`), realizando backup criptografado preventivo antes de atualizar e preservando 100% dos dados do cliente.
