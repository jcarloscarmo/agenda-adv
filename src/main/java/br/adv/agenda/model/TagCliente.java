package br.adv.agenda.model;

import java.util.Objects;

/**
 * Etiqueta / Tag colorida personalizável para categorizar clientes
 * (ex: Previdenciário, Trabalhista, Cível, Prioritário, Aguardando Docs).
 */
public class TagCliente {

    private int id;
    private String nome;
    private String corHex;

    public TagCliente() {}

    public TagCliente(int id, String nome, String corHex) {
        this.id = id;
        this.nome = nome;
        this.corHex = corHex;
    }

    public TagCliente(String nome, String corHex) {
        this(0, nome, corHex);
    }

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
    }

    public String getCorHex() {
        return (corHex != null && !corHex.isBlank()) ? corHex : "#2563eb";
    }

    public void setCorHex(String corHex) {
        this.corHex = (corHex != null && !corHex.isBlank()) ? corHex.trim() : "#2563eb";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TagCliente that)) return false;
        if (this.id > 0 && that.id > 0) {
            return this.id == that.id;
        }
        return this.getNome().equalsIgnoreCase(that.getNome());
    }

    @Override
    public int hashCode() {
        return id > 0 ? Integer.hashCode(id) : Objects.hash(getNome().toLowerCase());
    }

    @Override
    public String toString() {
        return getNome();
    }
}
