package br.adv.agenda;

import javafx.application.Application;

/**
 * Classe Launcher para inicialização de Fat JAR / Executável Windows sem restrição de módulo JavaFX.
 */
public class Launcher {
    public static void main(String[] args) {
        Application.launch(AgendaAdvApp.class, args);
    }
}
