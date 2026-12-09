# AgendaAdv — Cofre-CRM Criptografado para Escritórios de Advocacia

[![Java](https://img.shields.io/badge/Java-21%2B-orange)](https://adoptium.net/)
[![JavaFX](https://img.shields.io/badge/JavaFX-21-blue)](https://openjfx.io/)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

O **AgendaAdv** é um aplicativo desktop **100% offline e local-first** desenvolvido em JavaFX para escritórios de advocacia, advogados autônomos e despachantes gerenciarem **clientes, múltiplas credenciais (Gov.br, Meu INSS, e-CAC, FGTS, PJe etc.), alertas agendados e campos personalizados** com criptografia forte em disco — sem mensalidades e sem enviar dados sensíveis para terceiros.

---

## Principais Funcionalidades (v2.0.0)

- **Wizard de Primeiro Acesso:** configure o nome do escritório, crie sua própria **Senha Mestra** e escolha entre começar vazio, carregar **12 clientes fictícios de demonstração** ou importar sua planilha Excel/CSV existente.
- **Cofre de Múltiplas Credenciais por Cliente (1:N):** salve quantos acessos precisar por cliente (*Gov.br / Meu INSS*, *e-CAC*, *FGTS*, *PJe*, *E-mail* etc.), com máscara de senha e cópia em 1 clique.
- **Tags / Etiquetas Coloridas & Status:** organize clientes por área ou etapa (*Previdenciário*, *Trabalhista*, *Cível*, *Prioritário*, *Aguardando Docs*) e status (*Ativo*, *Pendente*, *Arquivado*).
- **Importador Genérico de Excel (`.xlsx`) e CSV (`.csv`):** mapeie visualmente qualquer planilha para os campos do sistema (com sugestões automáticas e criação automática de colunas personalizadas).
- **Colunas Personalizadas Dinâmicas:** crie campos extras (*Texto, Número, Data, Sim/Não, Lista*) e reordene colunas arrastando na tabela.
- **Central de Alertas Agendados:** agende lembretes por cliente com pop-up automático e alerta sonoro MP3, além de histórico de encerramento.
- **Impressão de Ficha do Cliente:** pré-visualização limpa com opção de incluir/ocultar credenciais e exportar para PDF ou impressora física.
- **Backup Criptografado Automático:** gera cópia criptografada do banco e dos metadados do cofre automaticamente ao fechar o programa, com suporte a **pasta espelho** (OneDrive, Google Drive, pendrive).
- **Sessão Sem Interrupções:** por padrão mantém o usuário logado até fechar o programa, com opção configurável de bloqueio por inatividade (`15`, `30` ou `60 min`) nos Ajustes.

---

## Arquitetura de Segurança (Privacidade / LGPD)

1. **Envelope Encryption (`VaultConfigService`):**
   - Uma **DEK** (*Data Encryption Key*) aleatória de 256 bits protege o banco de dados e os campos sensíveis.
   - A DEK é armazenada envelopada com **AES-256-GCM** em `data/vault.meta.json`, protegida por uma KEK derivada da Senha Mestra via **PBKDF2WithHmacSHA512** (120.000 iterações + salt aleatório).
   - Uma **Chave de Recuperação (Recovery Key)** de 120 bits é gerada na criação do cofre para redefinição segura de senha sem armazenar senhas em texto puro.
   - Trocar a senha mestra re-envelopa apenas a DEK instantaneamente.
2. **Dupla Criptografia em Disco:**
   - Banco de dados local criptografado com **SQLCipher** (`PRAGMA key`).
   - Campos sensíveis (Nome, CPF, Credenciais, Observações, Alertas) criptografados individualmente com **AES-256-GCM** (tag de autenticação de 128 bits) + **Blind Index HMAC-SHA256** para busca por CPF.
3. **Sessão em Memória com Token JWE/JWT:**
   - Todas as operações de leitura, gravação, exportação, impressão e configurações passam pelo validador `JwtJweTokenService` (AES-256-GCM + HMAC-SHA256).

---

## Instalação (Windows)

1. Baixe o instalador `AgendaAdv-2.0.0.msi` na aba **[Releases](https://github.com/jcarloscarmo/agenda-adv/releases)** (não exige Java instalado — o runtime já vai embutido).
2. Execute o `.msi`, escolha a pasta de instalação e abra pelo atalho **AgendaAdv**.
3. No primeiro acesso, siga o **Assistente de Configuração Inicial** para definir sua senha mestra e guardar sua chave de recuperação.

---

## Como Compilar do Código-Fonte

### Pré-requisitos
- **JDK 21+** (JDK 25 recomendado para `jpackage`)
- **Apache Maven 3.9+**
- **WiX Toolset** (apenas para gerar o instalador `.msi` no Windows)

### Rodar Testes e Gerar o JAR
```bash
mvn clean test
mvn package
```

### Gerar o Instalador `.msi` (Windows)
```powershell
.\scripts\build-msi.ps1
```
O script compila o projeto, executa a auditoria automática do JAR (garantindo que nenhum arquivo local privado seja empacotado), aplica `win.norestart=true` no `AgendaAdv.cfg` e gera o instalador em `dist\AgendaAdv-2.0.0.msi`.

---

## Licença

Distribuído sob a licença **MIT**. Consulte o arquivo [LICENSE](LICENSE) para mais detalhes.
