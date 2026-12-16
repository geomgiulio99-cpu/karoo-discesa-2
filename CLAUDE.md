# Discese KOM — estensione Karoo 3

Estensione per Hammerhead Karoo 3 che porta i **live segment in discesa**, che
Strava non sincronizza sui ciclocomputer (filtra i segmenti con pendenza media
inferiore a -0,25%). L'estensione ricostruisce la funzione per conto proprio.

Repository: `karoo-discesa-2` (utente `geomgiulio99-cpu`), nato dal template
`hammerheadnav/karoo-ext-template`.

## Come si compila

Non c'è ambiente di sviluppo locale: la build gira su **GitHub Actions**
(`.github/workflows/build.yml`, `./gradlew assembleDebug`). L'APK esce come
artifact `karoo-app-debug` e si installa sul Karoo tramite l'app
**Hammerhead Companion** (condividi l'APK → Companion → Installa).

Dopo ogni push: attendere la build verde, scaricare l'artifact, installare.

**Il keystore di debug sta nel repository** (`app/debug.keystore`, credenziali
standard `android`/`androiddebugkey`) ed è usato da `signingConfigs.debug`.
Senza, Gradle ne genererebbe uno nuovo a ogni build di CI: la firma cambierebbe
ogni volta, il Karoo rifiuterebbe l'aggiornamento con
`INSTALL_FAILED_UPDATE_INCOMPATIBLE` e l'unica via sarebbe disinstallare,
perdendo tutti i segmenti già sincronizzati. Non toccarlo.

Per diagnosticare sul dispositivo si usa **adb** (Impostazioni → About → Build
Number sette volte → Developer Options → USB Debugging). L'APK è `debuggable`,
quindi `run-as io.hammerhead.karooexttemplate` legge i dati salvati in
`shared_prefs/karoo_discesa.xml`, e `am start -n
io.hammerhead.karooexttemplate/.MainActivity` apre l'app anche quando la sua
icona non compare nella libreria Extensions. Nel logcat le tracce consegnate
alla mappa si vedono con `PolylineManager addPolyline()`.

## Struttura

    app/src/main/kotlin/io/hammerhead/karooexttemplate/
      MainActivity.kt                    app di servizio (sync, simulazione, armamento)
      extension/SegmentSync.kt           tutta la logica Strava
      extension/TemplateExtension.kt     estensione, tracker, campi dati, mappa
    app/src/main/res/layout/field_delta.xml
    app/src/main/res/xml/extension_info.xml
    app/src/main/res/values/strings.xml
    gradle/libs.versions.toml            karoo-ext DEVE essere 1.1.9 (la 1.1.3 del
                                         template non ha OnLocationChanged)

## Funzioni

- Sincronizza da Strava **tutti** i segmenti preferiti e li tiene in cache.
  Ognuno porta il flag `desc` (`average_grade < 0`): solo le discese vengono
  tracciate e armate, le altre stanno sulla mappa e basta. Il profilo
  altimetrico viene scaricato solo per le discese — una chiamata invece di due
  per tutti gli altri, e la loro mancanza di profilo non conta come
  sincronizzazione incompleta.
- Disegna le discese sulla mappa in arancione con bandierine INIZIO/FINE, e
  ogni altro preferito con una bandierina singola. Tutte riportano la
  velocità media del KOM davanti al nome.
- Campo dati **Discesa vicina**: metri dalla partenza della discesa più vicina.
- Campo dati **Distacco KOM** (grafico): dentro il segmento mostra a sinistra la
  media del KOM e la propria, a destra il distacco in grande (verde in vantaggio,
  rosso in ritardo) con sotto i km che mancano. Fuori dal segmento mostra la
  media oraria del giro in corso.
- Beep di avvicinamento, di ingresso e di uscita; giro automatico (`MarkLap`)
  **solo all'ingresso**; risultato finale fermo 15 secondi.
- Sincronizzazione automatica all'avvio dell'estensione, con notifica di sistema.
- Simulazione di una discesa dal pulsante nell'app, per collaudare senza uscire.
- Armamento manuale di un segmento: dalla mappa con "Vai a" su una bandierina,
  oppure dall'elenco nell'app. Ha la precedenza sulla scelta automatica e si
  consuma appena il segmento viene imboccato.
- Interruttore **"Salite e pianeggianti"** nell'app (spento di default, chiave
  `trackAll`). Acceso, l'estensione traccia anche i segmenti non in discesa —
  quelli che il Karoo lascia fuori dal suo tetto di 200 — cedendo il passo al
  live nativo dove c'è (vedi sotto). Spento, la lista tracciata torna alle sole
  discese e tutto il codice della cessione è inerte.

## Vincoli dell'API Strava (già verificati, non riesplorare)

- Le **classifiche** non sono più accessibili. Il KOM però arriva dal campo non
  documentato `xoms.kom` di `GET /segments/{id}`.
- Le tracce degli **altri atleti** non sono accessibili: il ritmo reale del
  recordman non è recuperabile. Per questo il confronto usa un modello di ritmo
  ricavato dal profilo altimetrico (`GET /segments/{id}/streams`), che
  distribuisce il tempo del KOM secondo le pendenze invece che a media costante.
- Il limite di richieste è la vera strettoia: **due chiamate per ogni segmento
  nuovo**. La sincronizzazione deve sempre salvare tutte le discese e arricchirle
  progressivamente — mai troncare la lista quando il limite viene raggiunto.

## Vincoli di karoo-ext (già verificati)

- Non esiste alcun evento di **tocco sulla mappa**. L'unico appiglio è
  `OnNavigationState.NavigatingToDestination`, che restituisce il POI scelto
  quando il rider preme "Vai a".
- Non è possibile inserirsi nella schermata nativa dei live segment. Esistono
  però i tipi di dato nativi `SEGMENT_KOM`, `SEGMENT_TIME`, `SEGMENT_PR` e
  simili: durante un segmento ufficiale si possono leggere tempo del KOM e
  lunghezza, e ricavarne la media, ma **non il nome del segmento**.
- `MarkLap` è un `data object` senza parametri: il menu lap che il Karoo mostra
  quando si segna un giro **non è sopprimibile**. O si segna il giro accettando
  il menu, o non lo si segna. Scelta presa: si segna solo all'ingresso.
- **La lista dei segmenti sincronizzati da Hammerhead non è esposta.** Non
  esiste modo di sapere in anticipo quali segmenti il nativo gestisca. Si scopre
  però in tempo reale: il tipo di dato `SEGMENT_TIME` emette valori solo mentre
  si è dentro un live segment nativo, quindi un consumer su quello fa da
  rilevatore. **Verificato su strada** il 15 settembre 2026: la cessione al
  nativo e il subentro sui segmenti oltre i 200 funzionano, con `NATIVE_WAIT`
  a 8 s e `NATIVE_IDLE` a 5 s. Il sospetto che `SEGMENT_OFF_TIME_REMAINING`
  tenesse lo stream acceso anche fuori dal segmento si è rivelato infondato.

## Il tetto dei 200 e la cessione al nativo

Il Karoo sincronizza **al massimo 200 segmenti Strava** (documentazione
Hammerhead ufficiale), e non sincronizza mai le discese. Oltre quella soglia il
live nativo semplicemente non esiste. La nostra estensione non ha alcun tetto:
scarica tutti i preferiti, quindi può coprire gli esclusi.

Il meccanismo di cessione riguarda **solo i segmenti non in discesa**, perché le
discese sono sempre nostre:

1. All'aggancio si parte **provvisori** (`provisional`): il cronometro corre, ma
   niente beep, niente giro, campo dati spento.
2. Se entro `NATIVE_WAIT` il cronometro nativo si accende, ritirata muta
   (`abortQuiet`) e il segmento finisce in `nativeHandled`, per non riprovarci.
3. Se non si fa vivo, si subentra: beep, giro e display, **tenendo il tempo già
   contato dall'aggancio** — i primi secondi non si perdono.
4. Se il nativo parte in ritardo, a subentro avvenuto, ci si ritira comunque.

L'avviso di avvicinamento e il campo "Discesa vicina" restano sulle sole
discese: sui non-discesa il preavviso lo dà già il nativo.
- I valori dei tipi di dato di sistema vanno letti con `dataPoint.singleValue`:
  il nome del campo cambia da tipo a tipo (per la media giro è `AVERAGE_SPEED`,
  non `SINGLE`).

## Lezioni imparate a caro prezzo (non ripetere questi errori)

- **Lo stato non va tenuto nei campi dati.** Il Karoo li ferma e riavvia quando
  vuole, azzerandolo: il tracciamento spariva a metà segmento. Tutto lo stato sta
  in `DescentTracker`, che vive nell'estensione.
- **Distanza dalla linea, non dai punti.** Le polilinee Strava sono semplificate
  e sui segmenti lunghi i punti distano centinaia di metri: misurando dal vertice
  più vicino si risultava "fuori traccia" pur essendo in strada.
- **Mai scartare un segmento senza KOM.** Alcune discese vengono ignorate da
  Strava: vanno tracciate comunque, mostrando il tempo che scorre.
- **L'aggancio non può basarsi su un cerchio attorno alla partenza:** ad alta
  velocità si scavalca tra due rilevamenti GPS. Si aggancia sul tracciato nel
  primo quarto, compensando il punto d'ingresso.
- **L'aggancio va però considerato provvisorio finché non si avanza davvero.**
  `onTrack` prende il punto più vicino in tutto il primo quarto: sui tornanti, o
  mentre si sta ancora salendo su una strada che passa entro `JOIN_OFF` dalla
  discesa, quel punto può essere centinaia di metri più avanti. Il cronometro
  partiva li' e la progressione restava ferma (è monotona, la posizione vera è
  più indietro): il distacco live saliva di un secondo al secondo, fino a
  decine di secondi, **senza che il risultato finale ne risentisse** — a fine
  segmento la distribuzione si annulla. Per questo il difetto si vedeva solo
  dal vivo. Ora la base scorre ogni 4 s finché non si vedono 15 m di
  avanzamento reale.
- **Un difetto che non tocca il numero finale può comunque rovinare quello
  live.** Verificare i due separatamente: il totale corretto non dimostra
  niente sulla correttezza istante per istante.
- **Progressione monotona e salti limitati** (80 m per secondo trascorso dall'ultimo
  rilevamento), altrimenti il rumore GPS fa credere di aver finito il segmento in
  anticipo.
- **Il cronometro parte dal punto di aggancio, non dalla linea di partenza,**
  e il KOM viene scontato della stessa frazione (`joinFrac`): le due misure
  devono sempre coprire lo stesso tratto di strada.
- **Alla chiusura non si regala il tratto non misurato.** Il tracciamento
  finisce quasi sempre con qualche metro non contato (polilinea semplificata,
  rilevamenti a ~1 Hz, progressione monotona): scontare comunque il KOM fino in
  fondo faceva uscire un risultato troppo generoso di diversi secondi — a fine
  discesa si leggeva 0 con 5-8 s di ritardo reale. Il tratto mancante va
  percorso al proprio ritmo medio.
- **Il limite di salto va commisurato al tempo trascorso,** non fisso: dopo una
  pausa dello stream di posizione un tetto fisso blocca la progressione per
  sempre, perché ogni rilevamento successivo è ancora più lontano.
- Il distacco è filtrato con una media esponenziale (alpha 0,15), altrimenti
  oscilla di decine di secondi sui segmenti lunghi.

## Collaudo

Verificare sul dispositivo, non solo compilare. La prova che smaschera i difetti
di stato: **entrare in un segmento, cambiare pagina e tornare indietro** — il
conteggio deve proseguire.

Per collaudare in casa: avviare un'attività, aprire l'app, premere
**SIMULA DISCESA**, tornare alla pagina di corsa (attenzione: genera giri veri).

Se si modifica la struttura dei dati salvati, cancellare i dati dell'app e
risincronizzare, altrimenti resta in uso la cache vecchia.

- **La propria media si misura come quella del KOM:** metri ufficiali del
  segmento (lunghezza Strava) diviso tempo. La media giro del Karoo usa la
  distanza GPS, piu' lunga sulle strade tortuose: il 29/11/2026 su Tetti
  Pietra Forata mostrava 35,2 km/h contro i 33,9 reali e il KOM sembrava preso.
- **Niente aggancio prima della linea di partenza:** con la proiezione
  schiacciata sul primo punto si agganciava fino a 40 m prima (`START_TOL`).

## Campo "Profilo discesa"

Campo grafico (`ProfileField.kt`) disegnato come il live segment nativo del
Karoo 3 (foto del 29/11/2026): fondo arancio, profilo pesca con bordo nero,
tratto fatto in giallo, traguardo a scacchi, km fatti / tempo / km mancanti in
basso. Giulio vuole **solo il KOM** come riferimento (niente PR o rivali): la
pastiglia col distacco e' grande, verde in vantaggio e rossa in ritardo, a
destra se il KOM e' davanti e a sinistra se e' dietro. A segmento finito, per
i 15 s del risultato, riquadro "NUOVO KOM" / "KOM NON PRESO" con i due tempi.
Bitmap ridotta a 320 px di larghezza e allargata dall'ImageView. Quote in
`elev` (101 punti), scaricate solo per le discese con la stessa chiamata
`streams` della curva. Il segnalino del KOM usa `komFracAt` (modello di ritmo).

## Correzioni del 01/12/2026

- **Conferma dell'aggancio dal punto di aggancio** (`baseAlong`), non da
  `alongMax`: alongMax avanza a ogni rilevamento, quindi sotto i 54 km/h la
  soglia dei 15 m non veniva mai superata e il cronometro si azzerava ogni 4 s
  per tutto il primo quarto (parita' finta, poi distacco che saliva di colpo).
  Rigiocata l'uscita su Sant'Antonio climb: ora il finale coincide con Strava.
- Riquadro medie: MEDIA (metri ufficiali / tempo) e KOM = media FISSA del
  detentore (lunghezza / tempo KOM). Giulio non vuole la media "da tenere"
  che si aggiorna (PER KOM, provata e tolta il 01/12/2026).
- Le salite sono tornate al live nativo (Giulio): `trackAll` e `nativeOff`
  spenti sul dispositivo, live Strava del Karoo riattivato ("ATTIVA TUTTO").
- Niente MarkLap: la media giro fuori dal segmento la calcoliamo noi a GPS.

## Layout sulla pagina mappa (01/12/2026)

- Il campo della Map Page ha altezza fissa: non si ridimensiona dall'editor e
  un secondo campo va di fianco. Spenti i "Pulsanti principali" (Impostazioni
  -> Icone pulsanti principali) la fascia scende fino al bordo dello schermo.
- MEDIA / PER KOM stanno in `MediaOverlay`: finestra Android sopra la mappa,
  subito sopra il campo (altezza passata da `fieldH`). Serve
  `adb shell appops set io.hammerhead.karooexttemplate SYSTEM_ALERT_WINDOW allow`
  (da ridare se si disinstalla l'app). Senza permesso le medie tornano nella
  fascia. Pagina dati a tutto schermo provata e scartata: senza mappa Giulio
  non vede dove andare.

## 02/12/2026: segmenti oltre i 200 e profilo Gravel

- Il live nativo non e' partito su "Gravel da Rinco a bivio sp22": non e' tra i
  200 che il Karoo sincronizza (294 preferiti). `trackAll` va tenuto ACCESO:
  i non-discesa li prende l'estensione solo se il nativo non parte entro 8 s.
  Quote scaricate per tutti i segmenti.
- Giulio esce anche col profilo Gravel: anche li' la Map Page deve avere
  "Profilo discesa" (aveva ancora "Distacco KOM"). Controllare tutti i profili
  usati quando si cambia campo.

## 12/12/2026: riquadro medie con la navigazione

- Con navigazione attiva (punto o traccia) il Karoo mette freccia e barra sotto
  la striscia e la alza di ~75 px: il riquadro finiva sopra il grafico.
  `tracker.navigating` (da OnNavigationState) + `MediaOverlay.NAV_LIFT = 76`,
  misurato sulla foto di Giulio, non provato in casa (senza GPS niente
  navigazione). Se e' ancora storto: ritoccare NAV_LIFT.

## 16/12/2026: riquadro medie stretto a destra

- La freccia della posizione sta sempre al centro (x 205-275 su 480): il
  riquadro MEDIA/KOM deve restare a destra di x = 300. Etichette 10sp, numeri
  21sp, larghezze minime fisse, margine destro 4 px. NAV_LIFT = 76 confermato.
- Provato sul Karoo con navigazione vera e GPS simulato lungo la discesa:
  `cmd location providers add-test-provider gps` dopo `appops set
  com.android.shell android:mock_location allow` (script gps.sh e poly.py in
  `D:\cartelle bloccate\karoo-discese-prova`). "Vai a" sulla bandierina FINE
  con la mappa sbloccata dal lucchetto. Alla fine togliere il provider di prova
  ed eliminare l'uscita.
- Si compila anche in locale: copia del progetto con il modulo `lib` di
  karoo-campanello al posto di karoo-ext da GitHub Packages. La firma e' la stessa.
