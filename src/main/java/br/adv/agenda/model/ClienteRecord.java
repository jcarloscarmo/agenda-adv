package br.adv.agenda.model;

import br.adv.agenda.util.CpfValidator;
import br.adv.agenda.util.TextNormalizer;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Modelo de domínio genérico do Cliente no AgendaAdv Open Source (v2.0).
 *
 * Em disco (SQLite), os campos sensíveis (nome, cpf, credenciais, customFields)
 * são armazenados criptografados com AES-256-GCM + SQLCipher (Envelope Encryption).
 */
public class ClienteRecord {

    public static final String STATUS_ATIVO = "ATIVO";
    public static final String STATUS_PENDENTE = "PENDENTE";
    public static final String STATUS_ARQUIVADO = "ARQUIVADO";

    private static final DateTimeFormatter DISPLAY_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private int id;
    private String nome;
    private String cpfFormatado;
    private String cpfNumeros;
    private String cpfHmacIndex;
    private String status = STATUS_ATIVO;
    private List<TagCliente> tags = new ArrayList<>();
    private List<CredencialCliente> credenciais = new ArrayList<>();
    private LocalDateTime ultimaVisita;
    private Map<String, String> customFields = new LinkedHashMap<>();
    private LocalDateTime criadoEm;
    private LocalDateTime editadoEm;

    // Cache auxiliar em memória para busca rápida
    private transient String nomeNormalizado;

    public ClienteRecord() {}

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public String getNome() {
        return nome != null ? nome : "";
    }

    public void setNome(String nome) {
        this.nome = nome != null ? nome.trim() : "";
        this.nomeNormalizado = TextNormalizer.normalize(this.nome);
    }

    public String getNomeNormalizado() {
        if (nomeNormalizado == null) {
            nomeNormalizado = TextNormalizer.normalize(nome);
        }
        return nomeNormalizado;
    }

    public String getCpfFormatado() {
        return cpfFormatado != null ? cpfFormatado : "";
    }

    public void setCpfFormatado(String cpfFormatado) {
        this.cpfFormatado = CpfValidator.formatCpf(cpfFormatado);
        this.cpfNumeros = CpfValidator.extractDigits(cpfFormatado);
    }

    public String getCpfNumeros() {
        if (cpfNumeros == null) {
            cpfNumeros = CpfValidator.extractDigits(cpfFormatado);
        }
        return cpfNumeros;
    }

    public String getCpfHmacIndex() {
        return cpfHmacIndex;
    }

    public void setCpfHmacIndex(String cpfHmacIndex) {
        this.cpfHmacIndex = cpfHmacIndex;
    }

    public String getStatus() {
        if (status == null || status.isBlank()) {
            return STATUS_ATIVO;
        }
        return status;
    }

    public void setStatus(String status) {
        if (STATUS_PENDENTE.equalsIgnoreCase(status)) {
            this.status = STATUS_PENDENTE;
        } else if (STATUS_ARQUIVADO.equalsIgnoreCase(status)) {
            this.status = STATUS_ARQUIVADO;
        } else {
            this.status = STATUS_ATIVO;
        }
    }

    public boolean isAtivo() {
        return STATUS_ATIVO.equalsIgnoreCase(getStatus());
    }

    public boolean isPendente() {
        return STATUS_PENDENTE.equalsIgnoreCase(getStatus());
    }

    public boolean isArquivado() {
        return STATUS_ARQUIVADO.equalsIgnoreCase(getStatus());
    }

    public String getStatusLabel() {
        return switch (getStatus()) {
            case STATUS_PENDENTE -> "Pendente";
            case STATUS_ARQUIVADO -> "Arquivado";
            default -> "Ativo";
        };
    }

    public List<TagCliente> getTags() {
        return tags;
    }

    public void setTags(List<TagCliente> tags) {
        this.tags = tags != null ? new ArrayList<>(tags) : new ArrayList<>();
    }

    public boolean hasTagId(int tagId) {
        return tags.stream().anyMatch(t -> t.getId() == tagId);
    }

    public String getTagsResumo() {
        if (tags == null || tags.isEmpty()) {
            return "";
        }
        return tags.stream().map(TagCliente::getNome).collect(Collectors.joining(", "));
    }

    public List<CredencialCliente> getCredenciais() {
        return credenciais;
    }

    public void setCredenciais(List<CredencialCliente> credenciais) {
        this.credenciais = credenciais != null ? new ArrayList<>(credenciais) : new ArrayList<>();
    }

    public CredencialCliente getCredencialPrincipal() {
        if (credenciais == null || credenciais.isEmpty()) {
            return null;
        }
        return credenciais.get(0);
    }

    public String getSenhaPrincipal() {
        CredencialCliente primary = getCredencialPrincipal();
        return primary != null ? primary.getSenha() : "";
    }

    public String getServicoPrincipal() {
        CredencialCliente primary = getCredencialPrincipal();
        return primary != null ? primary.getServico() : "";
    }

    public String getCredenciaisResumo() {
        if (credenciais == null || credenciais.isEmpty()) {
            return "";
        }
        CredencialCliente primary = credenciais.get(0);
        if (credenciais.size() == 1) {
            return primary.getServico();
        }
        return primary.getServico() + " (+" + (credenciais.size() - 1) + ")";
    }

    public LocalDateTime getUltimaVisita() {
        return ultimaVisita;
    }

    public void setUltimaVisita(LocalDateTime ultimaVisita) {
        this.ultimaVisita = ultimaVisita;
    }

    public String getUltimaVisitaFormatada() {
        return ultimaVisita != null ? ultimaVisita.format(DISPLAY_FMT) : "Nunca acessado";
    }

    public Map<String, String> getCustomFields() {
        return customFields;
    }

    public void setCustomFields(Map<String, String> customFields) {
        this.customFields = customFields != null ? new LinkedHashMap<>(customFields) : new LinkedHashMap<>();
    }

    public String getCustomFieldValue(String key) {
        if (customFields == null || key == null) return "";
        return customFields.getOrDefault(key, "");
    }

    public void setCustomFieldValue(String key, String value) {
        if (customFields == null) {
            customFields = new LinkedHashMap<>();
        }
        if (value == null || value.isBlank()) {
            customFields.remove(key);
        } else {
            customFields.put(key, value.trim());
        }
    }

    public LocalDateTime getCriadoEm() {
        return criadoEm;
    }

    public void setCriadoEm(LocalDateTime criadoEm) {
        this.criadoEm = criadoEm;
    }

    public LocalDateTime getEditadoEm() {
        return editadoEm;
    }

    public void setEditadoEm(LocalDateTime editadoEm) {
        this.editadoEm = editadoEm;
    }

    public String getEditadoEmFormatado() {
        return editadoEm != null ? editadoEm.format(DISPLAY_FMT) : "—";
    }
}
