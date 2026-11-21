package br.adv.agenda.model;

import br.adv.agenda.util.CpfValidator;
import br.adv.agenda.util.TextNormalizer;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Modelo de domínio do Cliente da Agenda do Escritório de Advocacia.
 *
 * Em disco (SQLite), os campos sensíveis (nome, cpf, senhaGov, originais, customFields)
 * são armazenados criptografados com AES-256-GCM + SQLCipher.
 * Em memória, só são instanciados mediante sessão autenticada.
 */
public class ClienteRecord {

    public static final String STATUS_LARANJA = "LARANJA"; // Nunca editado pelo usuário (extração original)
    public static final String STATUS_AZUL = "AZUL";       // Editado/Revisado pelo usuário

    private static final DateTimeFormatter DISPLAY_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private int id;
    private String nome;
    private String cpfFormatado;
    private String cpfNumeros;
    private String cpfHmacIndex;
    private String senhaGov;
    private String paginaAgenda;
    private String mesAgenda;
    private int ordemPagina;
    private String statusCarimbo = STATUS_LARANJA;
    private LocalDateTime ultimaVisita;
    private String nomeOriginal;
    private String cpfOriginal;
    private String senhaGovOriginal;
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

    public String getSenhaGov() {
        return senhaGov != null ? senhaGov : "";
    }

    public void setSenhaGov(String senhaGov) {
        this.senhaGov = senhaGov != null ? senhaGov.trim() : "";
    }

    public String getPaginaAgenda() {
        return paginaAgenda != null ? paginaAgenda : "";
    }

    public void setPaginaAgenda(String paginaAgenda) {
        this.paginaAgenda = paginaAgenda != null ? paginaAgenda.trim() : "";
        if (this.paginaAgenda.contains("-")) {
            this.mesAgenda = this.paginaAgenda.substring(0, this.paginaAgenda.indexOf('-')).toLowerCase();
        } else {
            this.mesAgenda = this.paginaAgenda.toLowerCase();
        }
    }

    public String getMesAgenda() {
        if (mesAgenda == null || mesAgenda.isBlank()) {
            setPaginaAgenda(paginaAgenda);
        }
        return mesAgenda != null ? mesAgenda : "";
    }

    public void setMesAgenda(String mesAgenda) {
        this.mesAgenda = mesAgenda;
    }

    public int getOrdemPagina() {
        return ordemPagina;
    }

    public void setOrdemPagina(int ordemPagina) {
        this.ordemPagina = ordemPagina;
    }

    public String getStatusCarimbo() {
        return statusCarimbo != null ? statusCarimbo : STATUS_LARANJA;
    }

    public void setStatusCarimbo(String statusCarimbo) {
        this.statusCarimbo = statusCarimbo;
    }

    public boolean isEditadoAzul() {
        return STATUS_AZUL.equalsIgnoreCase(statusCarimbo);
    }

    public LocalDateTime getUltimaVisita() {
        return ultimaVisita;
    }

    public void setUltimaVisita(LocalDateTime ultimaVisita) {
        this.ultimaVisita = ultimaVisita;
    }

    public String getUltimaVisitaFormatada() {
        if (ultimaVisita == null) {
            return "Nunca consultado";
        }
        return ultimaVisita.format(DISPLAY_FMT);
    }

    public String getNomeOriginal() {
        return nomeOriginal != null ? nomeOriginal : "";
    }

    public void setNomeOriginal(String nomeOriginal) {
        this.nomeOriginal = nomeOriginal;
    }

    public String getCpfOriginal() {
        return cpfOriginal != null ? cpfOriginal : "";
    }

    public void setCpfOriginal(String cpfOriginal) {
        this.cpfOriginal = cpfOriginal;
    }

    public String getSenhaGovOriginal() {
        return senhaGovOriginal != null ? senhaGovOriginal : "";
    }

    public void setSenhaGovOriginal(String senhaGovOriginal) {
        this.senhaGovOriginal = senhaGovOriginal;
    }

    public Map<String, String> getCustomFields() {
        return customFields;
    }

    public void setCustomFields(Map<String, String> customFields) {
        this.customFields = customFields != null ? new LinkedHashMap<>(customFields) : new LinkedHashMap<>();
    }

    public String getCustomFieldValue(String key) {
        if (customFields == null || key == null) {
            return "";
        }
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
        if (editadoEm == null) {
            return "Nunca editado";
        }
        return editadoEm.format(DISPLAY_FMT);
    }

    public boolean isCpfValido() {
        return CpfValidator.isValid(cpfFormatado);
    }

    public boolean isSemSenhaGov() {
        return senhaGov == null || senhaGov.isBlank();
    }
}
