# RUNBOOK - AFI APM Demo, Use Case 3 (Anomaly Detection)

Dieses Runbook beschreibt, wie die Demo lokal gestartet und die DB-Connection-
Pool-Ueberlastung reproduziert wird. Stand: Phase 1 (agentenfrei). Der
AppDynamics-Teil (Flow Map, Health Rule, Anomaly Detection) wird in Phase 2
ergaenzt, sobald Controller-Zugang und Agent-Binaries vorliegen.

## Voraussetzungen

- Docker und Docker Compose
- Optional: k6 lokal installiert, sonst laeuft k6 ueber den Docker-Container
  `grafana/k6` (Beispiele unten), oder man nutzt den Bash-Fallback
  `loadtest/overload.sh`

## Neue VM einrichten: Agenten installieren

Einmaliger Schritt, nur auf einer frischen Maschine noetig (nicht auf der
bestehenden Demo-Maschine, dort sind die Agenten bereits installiert). Ein
frischer `git clone` bringt den Code mit, aber zwei Dinge fehlen bewusst,
weil sie in `.gitignore` stehen:

- `.env` (Secrets, siehe `.env.example`)
- `agents/*` (lizenzierte Binaries, siehe `CLAUDE.md`: "Do not commit agent
  jars")

**Voraussetzungen auf der neuen VM:** Docker, Docker Compose, Git. Kein
lokales JDK/Maven noetig (alles baut im Container). Der Machine Agent
bringt seine eigene JRE mit (`agents/machine-agent/jre/`), braucht also
auch kein Host-Java.

```bash
git clone git@github.com:valentinjacot/dbpool.git
cd dbpool
git checkout phase3-5-service-topology   # oder main fuer die 3-Service-Demo
cp .env.example .env
# .env mit echten Werten fuellen: AGENT_ENABLED=true, CONTROLLER_HOST,
# CONTROLLER_PORT, SSL_ENABLED, ACCOUNT_NAME, ACCOUNT_ACCESS_KEY
```

**Agent-Binaries beschaffen.** Zwei Wege:

**a) Von der bestehenden Maschine kopieren (am schnellsten, kein erneuter
Portal-Login noetig):**

```bash
rsync -avz alte-maschine:/pfad/zu/dbpool/agents/java-agent/    ./agents/java-agent/
rsync -avz alte-maschine:/pfad/zu/dbpool/agents/machine-agent/ ./agents/machine-agent/
```

Der Database Agent muss nicht kopiert werden, siehe unten.

**b) Frisch vom AppDynamics-Download-Portal, falls keine bestehende
Maschine verfuegbar ist:**

- **Java Agent** ("AppServerAgent" / App Server Agent fuer Java): Zip komplett
  nach `./agents/java-agent/` entpacken. Flach entpacken, `javaagent.jar`
  muss direkt in diesem Ordner liegen (nicht in einem Unterordner) -
  `docker-compose.yml` mountet genau `./agents/java-agent` als
  `/opt/appdynamics` in alle 5 App-Services.
- **Machine Agent**: das **Linux 64-bit**-Bundle herunterladen (wichtig: die
  Linux-Variante, nicht die des eigenen Host-Betriebssystems - der Agent
  laeuft als Linux-Prozess auf dem Host bzw. im Container, siehe
  `appd/machine-agent/run.sh`). Flach nach `./agents/machine-agent/`
  entpacken. Danach zur Sicherheit:
  ```bash
  chmod +x agents/machine-agent/bin/machine-agent
  ```
- **Database Agent**: keine manuelle Installation noetig. `docker-compose.yml`
  zieht automatisch das offizielle Image `appdynamics/db-agent:latest` von
  Docker Hub (siehe `appd/healthrules.md` fuer den Hintergrund, warum das
  seit der 26.x-Version so ist statt eines lokalen Builds).

Danach normal weiterfahren mit Abschnitt 1 unten (`./stack.sh start` deckt
den Rest ab: Docker-Stack, DB-Agent-Container, Machine Agent auf dem Host).
Details und Verifikation pro Agent (Log-Zeilen, die eine erfolgreiche
Registrierung beim Controller zeigen) stehen in `appd/healthrules.md`.

## 1. Umgebung vorbereiten

```bash
cp .env.example .env
# .env bei Bedarf anpassen, Passwoerter sind fuer die Demo unkritisch
```

## 2. Stack starten

Einfachster Weg, deckt alles ab (Docker-Stack, DB-Agent, Machine Agent auf
dem Host, Health-Check):

```bash
./stack.sh start          # normaler Start, kein Rebuild
./stack.sh start --build  # nach Code-Aenderungen
./stack.sh status         # Container + Machine Agent + 24h-Baseline auf einen Blick
./stack.sh stop           # alles anhalten (Container bleiben erhalten, kein down -v)
./stack.sh restart
```

`stack.sh` startet die 24h-Baseline (`loadtest/baseline-24h.sh`) bewusst
nicht automatisch mit, damit ein Stack-Neustart nie versehentlich einen
laufenden Baseline-Lauf verwaist oder gegen einen kurz nicht erreichbaren
Stack weiterlaufen laesst. Baseline separat starten, siehe Abschnitt 4.

Manuell (was `stack.sh` im Hintergrund macht), falls man einzelne Teile
gezielt steuern will:

```bash
docker compose up -d --build
docker compose --profile appd up -d db-agent
./appd/machine-agent/run.sh start
docker compose ps
```

Erwartung: `afi-postgres`, `afi-orders`, `afi-inventory`, `afi-checkout`,
`afi-reporting`, `afi-frontend`, `afi-db-agent`, `afi-postgres-exporter`,
`afi-prometheus` und `afi-grafana` laufen, dazu der Machine Agent als
Host-Prozess. Postgres muss `healthy` sein, bevor die App-Services
hochfahren (Dependency in `docker-compose.yml`).

Health-Checks pruefen:

```bash
curl -s http://localhost:8080/api/shop/health
curl -s http://localhost:8081/actuator/health
curl -s http://localhost:8082/actuator/health
curl -s http://localhost:8083/actuator/health
curl -s http://localhost:8084/actuator/health
```

## 3. Kette pruefen (frontend -> orders -> inventory -> DB)

```bash
curl -s http://localhost:8080/api/shop/checkout | jq
```

Erwartete Antwort: `status: ok`, mit Order-Resultat (inkl. 5 Sekunden
Wartezeit wegen `pg_sleep(5)`) und Inventory-Liste. Das bestaetigt, dass die
komplette Kette funktioniert.

## 4. Normallast fahren (Baseline)

Mit lokal installiertem k6:

```bash
k6 run loadtest/normal.js
```

Ohne lokales k6, ueber Docker:

```bash
docker run --rm --network host -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/normal.js
```

Erwartung: stabile Antwortzeiten (dominiert durch die 5s `pg_sleep`), keine
Fehler, Pool bleibt ruhig. Das ist die Baseline fuer spaeter (Phase 2:
Anomaly-Detection-Baseline).

Pool-Zustand waehrend der Normallast beobachten:

```bash
curl -s http://localhost:8081/actuator/metrics/hikaricp.connections.active
curl -s http://localhost:8081/actuator/metrics/hikaricp.connections.pending
```

**Lange Baseline fuer das Anomaly-Detection-Training (z.B. 24h):**
`normal.js` eignet sich fuer einen kurzen Check, nicht fuer einen
unbeaufsichtigten Mehrstunden-Lauf. Dafuer gibt es
`loadtest/baseline-24h.sh` - laeuft im Hintergrund (uebersteht ein
getrenntes Terminal/SSH), gleiches Lastprofil wie `normal.js` (2
gleichzeitige Checkouts, Pool bleibt ruhig), mit periodischer
Zusammenfassung statt einem Log pro Request:

```bash
./loadtest/baseline-24h.sh start                # 24h gegen localhost:8080
./loadtest/baseline-24h.sh start 3600            # z.B. 1h als Kurztest
./loadtest/baseline-24h.sh status                # laeuft? letzte Zusammenfassung
./loadtest/baseline-24h.sh logs                  # Zusammenfassung live verfolgen (Strg+C zum Beenden der Anzeige)
./loadtest/baseline-24h.sh stop                  # vorzeitig abbrechen
```

Zusammenfassung alle 5 Minuten unter
`loadtest/.baseline-run/baseline.summary.log` (Request- und Fehlerzahl,
verbleibende Zeit). Getestet mit einem 20s-Lauf: startet im Hintergrund,
laeuft die volle Dauer durch, beendet sich selbst, raeumt die Pid-Datei
auf, 0 Fehler.

## 5. Ueberlastung ausloesen

Mit k6:

```bash
docker run --rm --network host -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/overload.js
```

Oder mit dem Bash-Fallback (30 gleichzeitige Requests, 300 total):

```bash
./loadtest/overload.sh 30 300
```

**Kombiniertes Szenario fuer die Live-Demo:** `loadtest/scenario.js` bzw.
`loadtest/scenario.sh` fahren Schritt 4 und 5 in einem Lauf: zuerst ruhige
Baseline (Standard 5 Minuten), danach automatisch die Ueberlastung
(Standard 2 Minuten). Damit muss man waehrend der Demo nichts manuell
umschalten.

Mit k6:

```bash
docker run --rm --network host -v "$PWD/loadtest:/scripts" \
  -e BASELINE_DURATION=5m -e OVERLOAD_DURATION=2m \
  grafana/k6 run /scripts/scenario.js
```

Oder mit dem Bash-Fallback (Reihenfolge: base_url, baseline_seconds,
overload_seconds, overload_concurrency):

```bash
./loadtest/scenario.sh http://localhost:8080 300 120 30
```

## 6. Ueberlastung ohne AppDynamics sichtbar machen

Das ist das Abnahmekriterium fuer Phase 1: die Anomalie ist erkennbar, auch
ohne Monitoring-Agent.

**a) HikariCP-Metriken via Actuator/Prometheus (waehrend der Ueberlastung
in einem zweiten Terminal laufen lassen):**

```bash
watch -n 1 'curl -s http://localhost:8081/actuator/metrics/hikaricp.connections.pending; echo; curl -s http://localhost:8081/actuator/metrics/hikaricp.connections.active'
```

Erwartung: `hikaricp.connections.active` steigt auf 5 (Poolgroesse),
`hikaricp.connections.pending` steigt darueber hinaus an, solange die Last
laeuft.

Alternative: Prometheus-Format direkt lesen:

```bash
curl -s http://localhost:8081/actuator/prometheus | grep hikaricp_connections
```

**b) HikariCP-Fehler im Log:**

```bash
docker compose logs -f orders
```

Erwartung: Meldungen wie

```
com.zaxxer.hikari.pool.HikariPool$PoolInitializationException
... Connection is not available, request timed out after 10000ms
SQLTransientConnectionException: orders-pool - Connection is not available, request timed out after 10000ms
```

sowie HTTP 502-Antworten vom `frontend` (Kette propagiert den Fehler von
`orders` nach `frontend`, sichtbar im Antwortcode von
`/api/shop/checkout`).

**c) Kontrast DB-Seite (fuer die spaetere Story in Phase 2):**

```bash
docker compose exec postgres psql -U appuser -d appdb -c "SELECT count(*) FROM pg_stat_activity WHERE state = 'active';"
```

Erwartung: nur wenige aktive Sessions (die mit `pg_sleep`), die Datenbank
selbst ist nicht ueberlastet. Das untermauert die Aussage aus dem Zielbild:
der Engpass ist der Pool, nicht die Datenbank.

**d) Grafana-Dashboard (visuelle Kontrolle ohne AppD, als Vergleichsbasis
fuer spaeter):**

Prometheus und Grafana sind Teil des Compose-Stacks (siehe
`observability/`) und scrapen die bereits vorhandenen Actuator-Endpunkte
sowie Postgres (via `postgres-exporter` mit dem `appd_monitor`-Benutzer).
Kein zusaetzlicher Schritt noetig, das Dashboard ist automatisch
provisioniert.

- Grafana: http://localhost:3001 (anonymer Viewer-Zugriff aktiv, Login
  `admin` / `admin` bzw. `$GRAFANA_ADMIN_PASSWORD` fuer Aenderungen). Port
  ueber `GRAFANA_HOST_PORT` in `.env` anpassbar, Standard 3001 statt 3000,
  damit kein Konflikt mit anderen lokalen Grafana-Stacks entsteht.
- Dashboard: "AFI UC3 - DB Connection Pool Overload (Phase 1, no AppD)"
- Prometheus direkt: http://localhost:9091 (Port ueber
  `PROMETHEUS_HOST_PORT` anpassbar, Standard 9091 statt 9090)

Panels:

1. Orders-Pool: aktive vs. idle Verbindungen (Maximum = 5)
2. Orders-Pool: `ThreadsAwaitingConnection` (Pending) mit Schwellenwerten
   bei 1 (Warning) und 5 (Critical), analog zur spaeteren Health Rule
   "Pool Exhaustion" aus `appd/healthrules.md`
3. Orders: Connection-Timeout-Fehler pro Minute
4. Frontend: 5xx-Fehlerrate (zeigt die Propagation von `orders` nach
   `frontend`)
5. Inventory-Pool: aktive Verbindungen (Kontrast, bleibt unberuehrt)
6. Postgres: verbundene Backends auf `appdb` (bleibt ruhig)

Waehrend `overload.js` oder `overload.sh` laeuft, das Dashboard offen
lassen (Auto-Refresh 5s, Zeitfenster 15 Minuten). Dies ist der direkte
Vergleichspunkt fuer die spaetere AppD-Ansicht (Flow Map, Health Rule,
Anomaly-Detection-Event): dieselben Signale, hier ohne Agent aus
Actuator-Metriken.

## 7. Ueberlastung beenden / zuruecksetzen

```bash
# Lasttest einfach abwarten oder abbrechen (Ctrl+C)
# Pool erholt sich automatisch, sobald keine neue Last mehr kommt
curl -s http://localhost:8081/actuator/metrics/hikaricp.connections.active
```

## 8. Phase 2 aktiv (Controller-Zugang vorhanden)

Controller-Zugang ist eingerichtet (`se-lab.saas.appdynamics.com`), alle
drei Agenten laufen und sind erfolgreich registriert:

- **Java Agent** auf `frontend`/`orders`/`inventory` (`AGENT_ENABLED=true`
  in `.env`, siehe `appd/entrypoint.sh`). Alle drei laufen zusaetzlich mit
  `uniqueHostId=afi-demo-host` (derselbe Wert wie beim Machine Agent unten),
  damit der Controller die drei Tier-Nodes mit diesem einen Host
  korreliert statt mit dem zufaelligen Hostnamen ihres jeweiligen
  Containers.
- **Database Agent** als Container `db-agent`
  (`docker compose --profile appd up -d db-agent`, Bild
  `appdynamics/db-agent:latest`).
- **Machine Agent** direkt auf dem Host, nicht im Container (ein
  containerisierter Machine Agent bekaeme nur einen weiteren zufaelligen
  Container-Hostnamen, nicht besser korreliert mit den App-Tiers als jeder
  andere Container). Start/Stop/Status:

  ```bash
  ./appd/machine-agent/run.sh start
  ./appd/machine-agent/run.sh status
  ./appd/machine-agent/run.sh logs
  ./appd/machine-agent/run.sh stop
  ```

  Laeuft mit `APPDYNAMICS_AGENT_UNIQUE_HOST_ID=afi-demo-host`, damit die
  gesamte Demo-Umgebung eine stabile, wiedererkennbare Host-Identitaet hat
  statt eines zufaelligen Hostnamens.

Falls `.env` keine echten Controller-Werte enthaelt, bleibt der Stack
100% Phase-1-Verhalten: `docker compose up -d` startet den Java Agent nicht
(`AGENT_ENABLED=false`), `db-agent` startet ueberhaupt nicht
(Compose-Profil `appd`, nicht Teil des Standard-Starts), und
`run.sh start` verbindet sich einfach nicht (kein Schaden, keine Aenderung
am Phase-1-Stack).

In der Controller-UI pruefen: 3 Tiers + 1 DB-Node + 1 Host-Node
(`afi-demo-host`) = 5 Komponenten auf der Flow Map. Die weiteren Schritte
(JMX-Metric-Regel, PostgreSQL-Collector, Anomaly-Detection-Baseline,
Health Rule, Policy/Action) sind in `appd/healthrules.md` dokumentiert.

## 9. Phase 3 (Branch, 5-Service-Topologie)

Auf dem Branch `phase3-5-service-topology` (noch nicht auf `main`): zwei neue
Services, `checkout` (Orchestrator zwischen `frontend` und `orders`/
`inventory`) und `reporting` (unabhaengiger, gesunder Kontroll-Konsument
derselben PostgreSQL). `frontend` ruft neu `checkout` auf statt `orders`/
`inventory` direkt, `checkout` faechert an `orders/slow` und `inventory`
auf. `reporting` liest nur schnelle Aggregationen, nie `pg_sleep`, eigener
Pool (`reporting-pool`, Groesse 10).

```bash
git checkout phase3-5-service-topology
docker compose down -v   # frischer DB-Init noetig (neue Tabelle checkout_log)
docker compose up -d --build
```

Kette pruefen (jetzt vier Sprungstellen):

```bash
curl -s http://localhost:8080/api/shop/checkout | jq   # frontend -> checkout -> orders + inventory
curl -s http://localhost:8084/api/reporting/summary | jq
```

Ueberlastung wie gewohnt starten (`overload.js`/`overload.sh`), zusaetzlich
laeuft jetzt in beiden Skripten eine dauerhafte, sehr niedrigfrequente
Kontroll-Last gegen `reporting` (Standard 3 Aufrufe/Minute, ueber
`REPORTING_RATE_PER_MIN` einstellbar).

- Neue Flow Map zeigen: `frontend -> checkout -> orders -> DB`, dazu
  `checkout -> inventory -> DB` und der unabhaengige `reporting -> DB`.
  7 Komponenten (5 Services + DB + Host).
- Beim Overload live zeigen: `orders` wird kritisch und faerbt ueber
  `checkout` bis `frontend` durch (Propagation ueber zwei Ebenen).
- Gleichzeitig bleibt `reporting` gruen, obwohl es dieselbe PostgreSQL
  nutzt. Aussage: gleiche Datenbank, anderes Ergebnis, also liegt der
  Engpass im Pool von `orders`, nicht in der DB. Das ist die
  Live-Differenzialdiagnose.
- Im Grafana-Dashboard (http://localhost:3001) zeigen die zwei neuen Panels
  "Checkout pool" und "Reporting pool" denselben Kontrast bereits ohne
  AppD: `checkout` bleibt ruhig (eigener kleiner Insert pro Aufruf),
  `reporting` bleibt vollstaendig flach.

Rueckfall auf die validierte 3-Service-Demo: `git checkout main`.

## 10. Szenario 2: Memory Leak in `inventory`

Zweites, vom Pool-Overload unabhaengiges Szenario (Branch
`memory-leak-scenario`). Beide lassen sich einzeln ausloesen: der
Pool-Overload ueber hohe Parallelitaet auf `orders/slow`, der Memory Leak
ueber einen Schalter in `inventory`. Das eine beeinflusst das andere nicht
(verifiziert: waehrend des Leaks bleibt `hikaricp_connections_pending` von
`orders` auf 0; waehrend des Overloads waechst der Leak nicht).

**Mechanik:** `inventory` hat einen "Snapshot-Cache", der bei aktivem Leak
pro Aufruf von `/api/inventory` 64 KB ablegt und nie wieder freigibt
(klassisches Leak-Muster: wachsende, langlebige Map). Standardmaessig aus,
die bisherige Demo ist also unveraendert. Eine Sicherheitsgrenze
(`LEAK_MAX_MB`, Standard 150 MB) stoppt das Wachstum, bevor die JVM
(Heap 256 MB) kippt.

Zweistufiger Ablauf:

1. **Fruehwarnung (`run`):** der Leak waechst bis zur Grenze, der Heap
   steigt auf rund 85 % und bleibt dort. Noch keine Auswirkung fuer die
   Benutzer (Antwortzeiten unveraendert, keine Fehler). Nur das
   Heap-Monitoring sieht das Problem. Das ist das Fenster fuer die
   Frueherkennung.
2. **Auswirkung (`crash`, optional):** die Grenze faellt weg. Sobald der
   Heap voll ist, geraet `inventory` innert rund 30 s in eine GC-Todesspirale
   (`OutOfMemoryError`, Timeouts), und der Ausfall propagiert ueber
   `checkout` bis `frontend`. Die JVM erholt sich nicht selbst.

```bash
# Normallast parallel laufen lassen, damit der Checkout-Pfad Verkehr hat:
docker run --rm --network host -e DURATION=15m -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/normal.js &

./loadtest/memleak.sh run            # 5 req/s, 64 KB/Aufruf: Grenze nach ca. 8 min
./loadtest/memleak.sh run 10 300     # doppelt so schnell (ca. 4 min), fuer kurze Demos
./loadtest/memleak.sh status         # Leak-Zustand und Heap
./loadtest/memleak.sh crash          # Stufe 2: Grenze aufheben, JVM kippt
./loadtest/memleak.sh recover        # Cache leeren, oder Container neu starten falls haengend
```

k6-Variante: `loadtest/memleak.js` (Parameter `RATE_PER_SEC`, `DURATION`,
`KB_PER_REQUEST`, `CRASH=true`).

**Ohne AppD sichtbar machen:** Grafana-Dashboard "AFI UC3 - Memory Leak in
inventory" (http://localhost:3001/d/afi-uc3-memory-leak, gleiche
Grafana-Instanz wie das Pool-Dashboard, oben rechts verlinkt). Was man
zeigt:

- **Heap used %** (oben links): steigt ueber die Schwellen 75 % (orange) und
  85 % (rot), waehrend Antwortzeiten und Fehlerrate noch unveraendert sind.
  Das ist die Frueherkennung.
- **Old Gen Floor** (oben rechts): was nach der GC uebrig bleibt, steigt
  stufenweise und faellt nie mehr zurueck. Die Signatur eines Leaks.
- **GC pro Minute**: kurz vor dem Kippen schiesst die GC-Zeit hoch (im Test
  von rund 0,03 auf 1,3 s/min, Sammlungen von rund 8 auf 53/min).
- **Response time** und **HTTP 5xx**: beim `crash` liefern `checkout` und
  `frontend` 502 nach rund 7 s (Timeouts in `checkout`, siehe unten),
  Propagation `inventory -> checkout -> frontend`.
- **Scrape status**: `inventory` wird DOWN, eine JVM in der GC-Todesspirale
  liefert nicht einmal mehr ihre eigenen Metriken (Luecke in den
  Heap-Panels).
- **Connection Pools**: bleiben bei 0 wartenden Threads. Gleiche Symptome
  oben in der Kette wie beim Pool-Overload, aber andere Ursache. Die
  Pool-Signale schliessen den Pool als Ursache aus.
- **Leak scenario control**: Kontrollwert der Demo
  (`inventory_leak_retained_bytes`), keine echte Diagnose-Metrik.

**Timeouts in `checkout`:** `checkout` ruft `orders` und `inventory` mit
Connect-Timeout 2 s und Read-Timeout 15 s auf
(`services.connect-timeout` / `services.read-timeout` in
`application.yml`). Ein haengender `inventory` wird so zu einem schnellen
502 statt zu einem Haenger. Die 15 s liegen sicher ueber dem schlimmsten
Fall von `orders/slow` beim Pool-Overload (3 s Connection-Timeout plus 5 s
`pg_sleep`). Der Pool-Overload verhaelt sich damit unveraendert
(verifiziert: 46 von 60 Requests mit 502, wie zuvor).

## Demo-Ablauf (Zielbild, inkl. Phase 2)

1. Flow Map zeigen: `frontend -> orders -> DB`, `orders -> inventory -> DB`,
   Hosts. Mindestens 5 Komponenten, alles gruen. (Phase 2)
2. `normal.js` kurz laufen lassen: stabile Antwortzeiten, Pool ruhig.
3. `overload.js` starten: `orders/slow` unter Last.
4. Live sichtbar machen:
   - HikariCP `ThreadsAwaitingConnection` steigt.
   - `orders` wird kritisch, Fehler `Connection is not available ... timed
     out`.
   - Anomalie propagiert auf `frontend` (Flow Map wird gelb/rot). (Phase 2)
   - Anomaly-Detection-Event, Health-Rule-Violation und Alert erscheinen.
     (Phase 2)
   - DB-Agent: DB ist ruhig, Engpass ist der Pool, nicht die DB. (Phase 2)
5. Aussage: das System hat die Anomalie frueh erkannt und propagiert
   (Event, Alert, Flow-Map-Faerbung).

Phase 1 deckt die Schritte 2 bis 4 (ohne Flow Map und ohne AppD-Events) sowie
den DB-Kontrast in Schritt 4 bereits ab. Phase 2 ergaenzt Flow Map, Anomaly
Detection, Health Rule und Alerting gemaess `appd/healthrules.md`.

## Stack stoppen

```bash
docker compose down
# mit -v werden auch die Postgres-Daten geloescht:
docker compose down -v
```
