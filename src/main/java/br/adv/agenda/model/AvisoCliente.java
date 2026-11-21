package br.adv.agenda.model;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Modelo de Aviso / Alerta Agendado para um Cliente.
 * Armazena data/hora do gatilho, observação do alerta, status (PENDENTE, ENCERRADO),
 * observação registrada no encerramento e referência aos dados do cliente.
 */
public class AvisoCliente {

    public static final String STATUS_PENDENTE = "PENDENTE";
    public static final String STATUS_ENCERRADO = "ENCERRADO";

    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm");
    private static final DateTimeFormatter SHORT_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private int id;
    private int clienteId;
    private LocalDateTime dataHoraAgendada;
    private String observacaoAviso;
    private String status = STATUS_PENDENTE;
    private String observacaoEncerramento;
    private LocalDateTime criadoEm;
    private LocalDateTime encerradoEm;

    // Dados do cliente hidratados em memória para exibição no Pop-up e na Central de Notificações
    private transient ClienteRecord cliente;

    public AvisoCliente() {}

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

    public LocalDateTime getDataHoraAgendada() {
        return dataHoraAgendada;
    }

    public void setDataHoraAgendada(LocalDateTime dataHoraAgendada) {
        this.dataHoraAgendada = dataHoraAgendada;
    }

    public String getDataHoraAgendadaFormatada() {
        return dataHoraAgendada != null ? dataHoraAgendada.format(DATE_TIME_FMT) : "";
    }

    public String getDataHoraAgendadaCurta() {
        return dataHoraAgendada != null ? dataHoraAgendada.format(SHORT_FMT) : "";
    }

    public String getObservacaoAviso() {
        return observacaoAviso != null ? observacaoAviso : "";
    }

    public void setObservacaoAviso(String observacaoAviso) {
        this.observacaoAviso = observacaoAviso != null ? observacaoAviso.trim() : "";
    }

    public String getStatus() {
        return status != null ? status : STATUS_PENDENTE;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public boolean isPendente() {
        return STATUS_PENDENTE.equalsIgnoreCase(status);
    }

    public boolean isEncerrado() {
        return STATUS_ENCERRADO.equalsIgnoreCase(status);
    }

    public boolean isVencidoOuNaHora() {
        return isPendente() && dataHoraAgendada != null && !dataHoraAgendada.isAfter(LocalDateTime.now());
    }

    public String getObservacaoEncerramento() {
        return observacaoEncerramento != null ? observacaoEncerramento : "";
    }

    public void setObservacaoEncerramento(String observacaoEncerramento) {
        this.observacaoEncerramento = observacaoEncerramento != null ? observacaoEncerramento.trim() : "";
    }

    public LocalDateTime getCriadoEm() {
        return criadoEm;
    }

    public void setCriadoEm(LocalDateTime criadoEm) {
        this.criadoEm = criadoEm;
    }

    public LocalDateTime getEncerradoEm() {
        return encerradoEm;
    }

    public void setEncerradoEm(LocalDateTime encerradoEm) {
        this.encerradoEm = encerradoEm;
    }

    public String getEncerradoEmFormatado() {
        return encerradoEm != null ? encerradoEm.format(SHORT_FMT) : "—";
    }

    public ClienteRecord getCliente() {
        return cliente;
    }

    public void setCliente(ClienteRecord cliente) {
        this.cliente = cliente;
    }
}
