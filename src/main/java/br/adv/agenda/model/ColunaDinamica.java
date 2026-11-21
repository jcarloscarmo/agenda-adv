package br.adv.agenda.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Metadados de uma Coluna Dinâmica criada pelo cliente em Ajustes.
 */
public class ColunaDinamica {

    public static final String TIPO_TEXTO = "TEXTO";
    public static final String TIPO_NUMERO = "NUMERO";
    public static final String TIPO_DATA = "DATA";
    public static final String TIPO_SIM_NAO = "SIM_NAO";
    public static final String TIPO_LISTA = "LISTA";

    private int id;
    private String chaveJson;
    private String tituloExibicao;
    private String tipoDado = TIPO_TEXTO;
    private List<String> opcoesLista = new ArrayList<>();
    private int ordemExibicao;
    private boolean visivel = true;
    private boolean filtravel = true;
    private boolean imprimivel = true;

    public ColunaDinamica() {}

    public ColunaDinamica(String chaveJson, String tituloExibicao, String tipoDado, int ordemExibicao) {
        this.chaveJson = chaveJson;
        this.tituloExibicao = tituloExibicao;
        this.tipoDado = tipoDado;
        this.ordemExibicao = ordemExibicao;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public String getChaveJson() {
        return chaveJson;
    }

    public void setChaveJson(String chaveJson) {
        this.chaveJson = chaveJson;
    }

    public String getTituloExibicao() {
        return tituloExibicao;
    }

    public void setTituloExibicao(String tituloExibicao) {
        this.tituloExibicao = tituloExibicao;
    }

    public String getTipoDado() {
        return tipoDado != null ? tipoDado : TIPO_TEXTO;
    }

    public void setTipoDado(String tipoDado) {
        this.tipoDado = tipoDado;
    }

    public List<String> getOpcoesLista() {
        return opcoesLista;
    }

    public void setOpcoesLista(List<String> opcoesLista) {
        this.opcoesLista = opcoesLista != null ? new ArrayList<>(opcoesLista) : new ArrayList<>();
    }

    public int getOrdemExibicao() {
        return ordemExibicao;
    }

    public void setOrdemExibicao(int ordemExibicao) {
        this.ordemExibicao = ordemExibicao;
    }

    public boolean isVisivel() {
        return visivel;
    }

    public void setVisivel(boolean visivel) {
        this.visivel = visivel;
    }

    public boolean isFiltravel() {
        return filtravel;
    }

    public void setFiltravel(boolean filtravel) {
        this.filtravel = filtravel;
    }

    public boolean isImprimivel() {
        return imprimivel;
    }

    public void setImprimivel(boolean imprimivel) {
        this.imprimivel = imprimivel;
    }

    @Override
    public String toString() {
        return tituloExibicao + " (" + tipoDado + ")";
    }
}
