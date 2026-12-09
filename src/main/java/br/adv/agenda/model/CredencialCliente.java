package br.adv.agenda.model;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Credencial armazenada no cofre do cliente (relação 1:N).
 * Permite manter múltiplas senhas/acessos por cliente (Gov.br, Meu INSS, e-CAC, FGTS, PJe, E-mail etc.),
 * todas criptografadas individualmente com AES-256-GCM + SQLCipher.
 */
public class CredencialCliente {

    public static final String SERVICO_GOV_BR = "Gov.br / Meu INSS";
    public static final List<String> SERVICOS_SUGERIDOS = List.of(
            SERVICO_GOV_BR,
            "e-CAC (Receita Federal)",
            "FGTS / Caixa",
            "PJe / Portal do Tribunal",
            "E-mail do Cliente",
            "Carteira de Trabalho Digital",
            "Outro Serviço"
    );

    private int id;
    private int clienteId;
    private String servico;
    private String usuarioLogin;
    private String senha;
    private String observacao;
    private int ordem;
    private LocalDateTime criadoEm;
    private LocalDateTime atualizadoEm;

    public CredencialCliente() {}

    public CredencialCliente(String servico, String usuarioLogin, String senha, String observacao) {
        setServico(servico);
        setUsuarioLogin(usuarioLogin);
        setSenha(senha);
        setObservacao(observacao);
    }

    public CredencialCliente copy() {
        CredencialCliente c = new CredencialCliente();
        c.setId(this.id);
        c.setClienteId(this.clienteId);
        c.setServico(this.servico);
        c.setUsuarioLogin(this.usuarioLogin);
        c.setSenha(this.senha);
        c.setObservacao(this.observacao);
        c.setOrdem(this.ordem);
        c.setCriadoEm(this.criadoEm);
        c.setAtualizadoEm(this.atualizadoEm);
        return c;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getClienteId() {
        return clienteId;
    }

    public void setClienteId(int clienteId) {
        this.clienteId = clienteId;
    }

    public String getServico() {
        return (servico != null && !servico.isBlank()) ? servico : SERVICO_GOV_BR;
    }

    public void setServico(String servico) {
        this.servico = servico != null ? servico.trim() : SERVICO_GOV_BR;
    }

    public String getUsuarioLogin() {
        return usuarioLogin != null ? usuarioLogin : "";
    }

    public void setUsuarioLogin(String usuarioLogin) {
        this.usuarioLogin = usuarioLogin != null ? usuarioLogin.trim() : "";
    }

    public String getSenha() {
        return senha != null ? senha : "";
    }

    public void setSenha(String senha) {
        this.senha = senha != null ? senha.trim() : "";
    }

    public String getObservacao() {
        return observacao != null ? observacao : "";
    }

    public void setObservacao(String observacao) {
        this.observacao = observacao != null ? observacao.trim() : "";
    }

    public int getOrdem() {
        return ordem;
    }

    public void setOrdem(int ordem) {
        this.ordem = ordem;
    }

    public LocalDateTime getCriadoEm() {
        return criadoEm;
    }

    public void setCriadoEm(LocalDateTime criadoEm) {
        this.criadoEm = criadoEm;
    }

    public LocalDateTime getAtualizadoEm() {
        return atualizadoEm;
    }

    public void setAtualizadoEm(LocalDateTime atualizadoEm) {
        this.atualizadoEm = atualizadoEm;
    }
}
