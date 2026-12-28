# Pisolino

App Android per Wear OS per registrare un pisolino, con una Tile per avviare o terminare la sessione senza aprire l'app.

## Funzioni

- Avvio e termine del pisolino dall'app.
- Visualizzazione della durata del pisolino in corso e del tempo trascorso dal risveglio.
- Salvataggio locale degli orari e della durata dell'ultimo pisolino.
- Tile Wear OS con azione START/STOP, che usa gli stessi dati dell'app.
- Interfaccia scura ispirata a Wear OS e icona notturna a mezzaluna.

## Tile

Dopo aver installato l'app sullo smartwatch, aggiungere **Pisolino** al carosello delle Tile dalle impostazioni di modifica delle Tile dell'orologio. La Tile mostra i dati aggiornati quando Wear OS ne richiede il rendering; il sistema controlla la frequenza di aggiornamento e non garantisce un refresh visivo al secondo.

## Ottimizzazione display rotondo 40 mm

La schermata principale adatta dimensioni di testo e larghezza del pulsante alla larghezza logica del display. Margini laterali ridotti, pulsante compatto e testi limitati a una o due righe mantengono le informazioni nell'area centrale leggibile del quadrante circolare.

## Build

La build debug viene eseguita da GitHub Actions con JDK 17, Android SDK 35 e Gradle 8.9. Il file APK viene pubblicato come artifact della workflow `Android build`.

## Progetto

- Android Gradle Plugin: 8.7.3
- Kotlin: 2.0.21
- Compile SDK: 35
- Min SDK: 30
- Wear Tiles: 1.6.2
- ProtoLayout: 1.4.2

Il Gradle Wrapper non è incluso; la pipeline GitHub Actions installa Gradle 8.9 e produce l'APK debug.
