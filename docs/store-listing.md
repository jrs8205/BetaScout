# Store listing material (Aptoide and friends)

Everything a store listing needs, in all seven app languages. Screenshots live in
`store-assets/` (not committed — regenerate any time; see the checklist at the
bottom).

## Basics

| Field | Value |
|---|---|
| App name | BetaScout |
| Package | `org.jarsi.betascout` |
| Category | Tools |
| Price | Free, no ads, no in-app purchases |
| License | Apache 2.0 (open source) |
| Website | https://github.com/jrs8205/BetaScout |
| Privacy policy | https://github.com/jrs8205/BetaScout/blob/main/PRIVACY.md |
| Support | https://github.com/jrs8205/BetaScout/issues |
| Icon | `app/src/main/res/mipmap-*/ic_launcher*` (from the repo build) |

## Short description (80 characters maximum)

**en:** Find and watch Google Play betas before or after installing an app

**fi:** Löydä Google Playn betoja ja seuraa niitä jo ennen sovelluksen asennusta

**de:** Google-Play-Betas finden und schon vor der Installation beobachten

**es:** Encuentra y sigue betas de Google Play incluso antes de instalar la app

**fr:** Trouvez et suivez les bêtas Google Play avant même d’installer une appli

**it:** Trova e segui le beta di Google Play anche prima di installare un’app

**pt-BR:** Encontre e acompanhe programas beta do Google Play até antes de instalar o app

## Full description

Each block matches the corresponding store metadata.

**en:**

> Which of your apps have a Google Play beta? BetaScout helps you find testing programs and spot openings, even for apps you haven’t installed.
>
> WHAT IT DOES
> • Use the bottom bar to switch between Apps, Watchlist, Search and Settings. Search your phone and the catalog locally.
> • Paste or share a Play link to review an app before tracking it. An app stays on your watchlist when you install or remove it. When signed in, you can get an immediate check after confirming a new app.
> • After you sign in, see your memberships and which betas were open, full or closed at the last check. Open the official page to join yourself. BetaScout never joins for you.
> • When signed in, get an alert when a scan finds an opening in a watched beta. Set reminders for installed apps and keep private notes.
> • Follow a scan or leave it running. See what changed in the summary and browse local history for each app and account. Signing out clears results and history for all accounts.
>
> PRIVACY
> No ads, analytics or telemetry. Open source (Apache 2.0). BetaScout never sends your whole app list or memberships to the catalog server.
> • Catalog download. BetaScout refreshes the catalog from the project’s server. You can change the address in Advanced settings.
> • Optional Google sign-in and testing pages. Google sees each app BetaScout checks with your account, normally nearly all installed apps and every app tracked on this device, including apps added while signed out or under another account.
> • Optional Google Play search is off by default. Google receives words without your account after you pause for a second or press the keyboard Search key (at least three characters). Play links are handled locally and never sent as search terms.
> • Discovery sharing is off by default. If you opt in, only the package names of installed apps whose betas aren’t in the catalog yet go to your chosen catalog server, including those found before you turned sharing on.
> Links you open in Play, a browser or another app, including support and Instagram links, use that app’s privacy settings.
>
> LANGUAGES
> English, Spanish, German, French, Italian, Brazilian Portuguese and Finnish.
>
> GOOD TO KNOW
> The catalog and reminders work without signing in. While you’re signed in, BetaScout checks apps automatically in the background on its own schedule. Signing in from Settings starts a scan. If you skip the first full scan, checks run gradually. Automatic reading of testing pages is a gray area under Google’s terms. A small risk to your account cannot be ruled out.

**fi:**

> Mihin Google Playn betoihin mahtuu? BetaScout auttaa löytämään beta-ohjelmat myös sovelluksille, joita et ole asentanut.
>
> MITÄ SE TEKEE
> • Alapalkissa ovat Sovellukset, Vahti, Haku ja Asetukset. Haku etsii sovelluksia puhelimesta ja katalogista paikallisesti.
> • Liitä tai jaa Play-linkki ja tarkista sovellus ennen seurannan aloittamista. Seuranta säilyy, kun asennat tai poistat sovelluksen. Kirjautuneena sovellus voidaan tarkistaa heti, kun vahvistat seurannan.
> • Kun olet kirjautunut, näet jäsenyytesi ja sen, mitkä betat olivat viime tarkistuksessa auki, täynnä tai suljettuja. Liity itse virallisella sivulla. BetaScout ei koskaan liity puolestasi.
> • Kun olet kirjautunut, saat ilmoituksen, kun skannaus havaitsee vapaan paikan seuraamassasi betassa. Aseta muistutuksia asennetuille sovelluksille ja kirjoita omia muistiinpanoja.
> • Seuraa skannausta tai jätä se taustalle. Yhteenveto näyttää muutokset. Sovelluskohtainen historia tallentuu puhelimeen tileittäin. Uloskirjautuminen poistaa kaikkien tilien tulokset ja historian.
>
> YKSITYISYYS
> Ei mainoksia, analytiikkaa eikä telemetriaa. Avointa lähdekoodia (Apache 2.0). BetaScout ei lähetä katalogipalvelimelle koko sovelluslistaasi eikä jäsenyyksiäsi.
> • Katalogin lataus. BetaScout päivittää katalogin projektin palvelimelta. Osoitteen voi vaihtaa lisäasetuksissa.
> • Vapaaehtoinen Google-kirjautuminen ja testisivut. Google näkee jokaisen sovelluksen, jonka BetaScout tarkistaa tililläsi. Tavallisesti näitä ovat lähes kaikki asennetut ja kaikki tällä laitteella seuratut sovellukset, myös kirjautumatta tai toisella tilillä lisätyt.
> • Google Play -haku on oletuksena pois käytöstä. Jos otat sen käyttöön, vähintään kolmen merkin hakusanat lähetetään Googlelle ilman Google-tiliäsi sekunnin kirjoitustauon jälkeen tai kun painat näppäimistön hakupainiketta. Play-linkit käsitellään paikallisesti, eikä niitä lähetetä hakusanoina.
> • Löytöjen jakaminen on oletuksena pois käytöstä. Jos sallit jakamisen, valitulle katalogipalvelimelle lähetetään vain niiden asennettujen sovellusten pakettinimet, joiden betaa katalogissa ei vielä ole, myös ennen jakamisen käyttöönottoa löytyneet.
> Playssa, selaimessa tai muussa sovelluksessa avaamiisi linkkeihin, myös tuki- ja Instagram-linkkeihin, sovelletaan kyseisen sovelluksen tietosuoja-asetuksia.
>
> KIELET
> Englanti, espanja, saksa, ranska, italia, brasilianportugali ja suomi.
>
> HYVÄ TIETÄÄ
> Katalogi ja muistutukset toimivat kirjautumatta. Kun olet kirjautunut, BetaScout tarkistaa sovelluksia automaattisesti taustalla oman aikataulunsa mukaan. Kirjautuminen asetuksista käynnistää skannauksen. Jos ohitat ensimmäisen täyden skannauksen, sovellukset tarkistetaan vähitellen. Testisivujen automaattinen luku on Googlen ehtojen harmaata aluetta, joten pientä tiliriskiä ei voi sulkea pois.

**de:**

> Wo ist ein Platz in einer Beta frei? BetaScout findet Testprogramme bei Google Play auch für Apps, die du noch nicht installiert hast.
>
> WAS ES MACHT
> • Über die untere Leiste wechselst du zwischen Apps, Beobachtet, Suche und Einstellungen. Durchsuche dein Gerät und den Katalog lokal.
> • Füge einen Play-Link ein oder teile ihn, um die App vor dem Beobachten zu prüfen. Die Beobachtung bleibt beim Installieren und Deinstallieren erhalten. Wenn du angemeldet bist, kann die App direkt nach deiner Bestätigung geprüft werden.
> • Nach der Anmeldung siehst du deine Mitgliedschaften und welche Betas beim letzten Scan offen, voll oder geschlossen waren. Du trittst auf der offiziellen Seite selbst bei. BetaScout tritt nie für dich bei.
> • Wenn du angemeldet bist, erhältst du eine Benachrichtigung, sobald ein Scan einen freien Platz in einer beobachteten Beta findet. Richte Erinnerungen für installierte Apps ein und schreibe private Notizen.
> • Verfolge den Scan oder lass ihn weiterlaufen. Die Zusammenfassung zeigt Änderungen. Der Verlauf bleibt lokal je App und Konto. Die Abmeldung löscht Ergebnisse und Verlauf aller Konten.
>
> PRIVATSPHÄRE
> Keine Werbung, Analyse oder Telemetrie. Open Source (Apache 2.0). BetaScout sendet weder deine gesamte App-Liste noch deine Mitgliedschaften an den Katalogserver.
> • Katalogdownload. BetaScout aktualisiert den Katalog vom Projektserver. Unter „Erweitert“ kannst du die Adresse ändern.
> • Freiwillige Google-Anmeldung und Testseiten. Google sieht jede App, die BetaScout mit deinem Konto prüft. Das sind in der Regel fast alle installierten und alle hier beobachteten Apps, auch die ohne Anmeldung oder mit einem anderen Konto hinzugefügten.
> • Die optionale Google-Play-Suche ist standardmäßig aus. Ab drei Zeichen erhält Google die Suchbegriffe ohne dein Konto nach einer Sekunde Schreibpause oder beim Drücken der Suchtaste der Tastatur. Play-Links bleiben lokal und werden nie als Suchbegriffe gesendet.
> • Das Teilen von Funden ist standardmäßig aus. Wenn du zustimmst, gehen nur Paketnamen installierter Apps, deren Betas noch im Katalog fehlen, an den gewählten Katalogserver. Das gilt auch für Funde vor dem Einschalten der Freigabe.
> Für Links, die du in Play, im Browser oder in einer anderen App öffnest, auch für Unterstützung und Instagram, gelten die Datenschutzeinstellungen der jeweiligen App.
>
> SPRACHEN
> Englisch, Spanisch, Deutsch, Französisch, Italienisch, brasilianisches Portugiesisch und Finnisch.
>
> GUT ZU WISSEN
> Katalog und Erinnerungen funktionieren ohne Anmeldung. Solange du angemeldet bist, prüft BetaScout Apps automatisch nach eigenem Zeitplan im Hintergrund. Die Anmeldung in den Einstellungen startet einen Scan. Überspringst du den ersten vollständigen Scan, werden die Apps nach und nach geprüft. Das automatische Lesen der Testseiten ist nach Googles Bedingungen eine Grauzone. Ein geringes Risiko für dein Konto lässt sich nicht ausschließen.

**es:**

> ¿En qué betas quedan plazas? BetaScout encuentra programas de pruebas de Google Play incluso para apps que no tienes instaladas.
>
> QUÉ HACE
> • Usa la barra inferior para pasar de Apps a Seguimiento, Buscar o Ajustes. Busca en el teléfono y el catálogo de forma local.
> • Pega o comparte un enlace de Play y revisa la app antes de seguirla. El seguimiento se mantiene al instalar o desinstalar la app. Si has iniciado sesión, la app se puede comprobar en cuanto confirmes el seguimiento.
> • Tras iniciar sesión, consulta tus participaciones y qué betas estaban abiertas, completas o cerradas en la última verificación. Tú decides si te unes en la página oficial. BetaScout nunca se inscribe por ti.
> • Si has iniciado sesión, recibirás un aviso cuando una verificación detecte una plaza libre en una beta que sigues. Configura recordatorios para las apps instaladas y guarda notas privadas.
> • Sigue la verificación o déjala en segundo plano. El resumen muestra los cambios. El historial se guarda en el teléfono por app y cuenta. Al cerrar sesión se borran los resultados y el historial de todas las cuentas.
>
> PRIVACIDAD
> Sin anuncios, analíticas ni telemetría. Código abierto (Apache 2.0). BetaScout nunca envía tu lista completa de apps ni tus participaciones al servidor del catálogo.
> • Descarga del catálogo. BetaScout actualiza el catálogo desde el servidor del proyecto. Puedes cambiar la dirección en Opciones avanzadas.
> • Inicio de sesión opcional con Google y páginas de pruebas. Google ve cada app que BetaScout verifica con tu cuenta. Normalmente son casi todas las apps instaladas y todas las que se siguen en este dispositivo, incluso las añadidas sin iniciar sesión o con otra cuenta.
> • La búsqueda opcional en Google Play está desactivada por defecto. A partir de tres caracteres, Google recibe la búsqueda sin tu cuenta tras un segundo sin escribir o al pulsar la tecla de búsqueda del teclado. Los enlaces de Play se procesan localmente y nunca se envían como búsquedas.
> • Compartir hallazgos está desactivado por defecto. Si lo activas, solo se envían al servidor de catálogo elegido los nombres de paquete de las apps instaladas cuyas betas aún no están en el catálogo, incluidas las encontradas antes de activar el envío.
> Los enlaces que abras en Play, el navegador u otra app, incluidos los de apoyo e Instagram, se rigen por los ajustes de privacidad de esa app.
>
> IDIOMAS
> Inglés, español, alemán, francés, italiano, portugués de Brasil y finés.
>
> CONVIENE SABER
> El catálogo y los recordatorios funcionan sin iniciar sesión. Mientras tengas la sesión iniciada, BetaScout verifica las apps automáticamente en segundo plano según su propio horario. Iniciar sesión desde Ajustes inicia una verificación. Si omites la primera verificación completa, las apps se verifican poco a poco. La lectura automática de las páginas de pruebas es una zona gris en las condiciones de Google y no se puede descartar un pequeño riesgo para tu cuenta.

**fr:**

> Quelles bêtas ont encore de la place ? BetaScout trouve des programmes de test Google Play même pour les applis que vous n’avez pas installées.
>
> CE QU'IL FAIT
> • La barre du bas donne accès à Applis, Suivies, Recherche et Paramètres. Recherchez des applis localement sur le téléphone et dans le catalogue.
> • Collez ou partagez un lien Play et vérifiez l’appli avant de la suivre. Le suivi se poursuit après installation ou désinstallation. Une fois connecté, vous pouvez obtenir une première vérification dès la confirmation du suivi.
> • Une fois connecté, retrouvez vos adhésions et les bêtas ouvertes, complètes ou fermées lors de la dernière analyse. Vous seul décidez de vous inscrire sur la page officielle. BetaScout ne vous inscrit jamais.
> • Si vous êtes connecté, vous recevez une alerte quand une analyse détecte une place libre dans une bêta suivie. Programmez des rappels pour les applis installées et ajoutez des notes privées.
> • Suivez l’analyse ou laissez-la tourner en arrière-plan. Le résumé montre les changements. L’historique reste sur le téléphone par appli et par compte. La déconnexion efface les résultats et l’historique de tous les comptes.
>
> CONFIDENTIALITÉ
> Sans publicité, analyse d’utilisation ni télémétrie. Code ouvert (Apache 2.0). BetaScout n’envoie jamais au serveur du catalogue la liste complète de vos applis ni vos adhésions.
> • Téléchargement du catalogue. BetaScout actualise le catalogue depuis le serveur du projet. Vous pouvez changer l’adresse dans Paramètres avancés.
> • Connexion facultative à Google et pages de test. Google voit chaque appli vérifiée par BetaScout avec votre compte. Il s’agit généralement de presque toutes les applis installées et de toutes celles suivies sur cet appareil, même celles ajoutées sans connexion ou avec un autre compte.
> • La recherche facultative sur Google Play est désactivée par défaut. À partir de trois caractères, les termes sont envoyés à Google sans votre compte après une seconde de pause ou dès que vous appuyez sur la touche de recherche du clavier. Les liens Play sont traités localement et jamais envoyés comme termes de recherche.
> • Le partage des découvertes est désactivé par défaut. Si vous l’activez, seuls les noms de paquet des applis installées dont la bêta manque encore au catalogue sont transmis au serveur choisi, même si la bêta a été trouvée avant l’activation du partage.
> Les liens ouverts dans Play, le navigateur ou une autre appli, y compris les liens de soutien et Instagram, suivent les paramètres de confidentialité de cette appli.
>
> LANGUES
> Anglais, espagnol, allemand, français, italien, portugais du Brésil et finnois.
>
> BON À SAVOIR
> Le catalogue et les rappels fonctionnent sans connexion au compte. Tant que vous êtes connecté, BetaScout vérifie les applis automatiquement en arrière-plan selon son propre calendrier. Une connexion depuis les paramètres lance une analyse. Si vous ignorez la première analyse complète, les applis sont vérifiées progressivement. La lecture automatique des pages de test relève d’une zone grise des conditions de Google. Un faible risque pour votre compte ne peut être exclu.

**it:**

> In quali beta c’è posto? BetaScout trova i programmi di test di Google Play anche per le app che non hai installato.
>
> COSA FA
> • Usa la barra in basso per passare tra App, Seguite, Cerca e Impostazioni. Cerca in locale sul telefono e nel catalogo.
> • Incolla o condividi un link di Play per controllare l’app prima di seguirla. Continui a seguirla anche quando la installi o la disinstalli. Se hai effettuato l’accesso, l’app può essere controllata appena confermi di volerla seguire.
> • Dopo l’accesso, vedi le tue adesioni e quali beta erano aperte, al completo o chiuse all’ultima verifica. Aderisci personalmente dalla pagina ufficiale. BetaScout non si iscrive mai al posto tuo.
> • Se hai effettuato l’accesso, ricevi un avviso quando una verifica trova un posto libero in una beta che segui. Imposta promemoria per le app installate e scrivi note private.
> • Segui la verifica o lasciala proseguire in background. Il riepilogo mostra le modifiche. La cronologia resta sul telefono per app e account. Uscendo elimini i risultati e la cronologia di tutti gli account.
>
> PRIVACY
> Niente pubblicità, analisi dell’utilizzo o telemetria. Codice open source (Apache 2.0). BetaScout non invia mai al server del catalogo l’elenco completo delle tue app né le tue adesioni.
> • Download del catalogo. BetaScout aggiorna il catalogo dal server del progetto. Puoi cambiare indirizzo in Impostazioni avanzate.
> • Accesso facoltativo con Google e pagine di test. Google vede ogni app che BetaScout verifica con il tuo account. Di norma si tratta di quasi tutte le app installate e di tutte quelle seguite su questo dispositivo, anche quelle aggiunte senza accesso o con un altro account.
> • La ricerca facoltativa su Google Play è disattivata per impostazione predefinita. Con almeno tre caratteri, Google riceve i termini senza il tuo account dopo una pausa di un secondo o quando premi il tasto di ricerca della tastiera. I link di Play vengono elaborati in locale e mai inviati come termini di ricerca.
> • La condivisione delle scoperte è disattivata per impostazione predefinita. Se la attivi, al server del catalogo scelto vengono inviati solo i nomi dei pacchetti delle app installate con beta ancora assenti dal catalogo, comprese quelle trovate prima di attivare la condivisione.
> I link aperti in Play, nel browser o in un’altra app, inclusi quelli di sostegno e Instagram, seguono le impostazioni di privacy di quell’app.
>
> LINGUE
> Inglese, spagnolo, tedesco, francese, italiano, portoghese brasiliano e finlandese.
>
> DA SAPERE
> Catalogo e promemoria funzionano senza accesso. Finché hai effettuato l’accesso, BetaScout verifica le app automaticamente in background a intervalli programmati. L’accesso dalle impostazioni avvia una verifica. Se salti la prima verifica completa, le app vengono controllate gradualmente. La lettura automatica delle pagine di test è una zona grigia delle condizioni di Google. Non si può escludere un piccolo rischio per l’account.

**pt-BR:**

> Quais programas beta têm vagas? O BetaScout encontra programas de teste do Google Play até para apps que você ainda não instalou.
>
> O QUE ELE FAZ
> • Use a barra inferior para alternar entre Apps, Acompanhados, Pesquisar e Configurações. Pesquise no celular e no catálogo localmente.
> • Cole ou compartilhe um link do Play e confira o app antes de acompanhá-lo. O acompanhamento continua quando você instala ou desinstala o app. Após o login, o app pode ser verificado assim que você confirmar o acompanhamento.
> • Após o login, veja suas participações e quais programas beta estavam abertos, lotados ou encerrados na última verificação. Você decide se quer participar na página oficial. O BetaScout nunca faz a inscrição por você.
> • Se você fez login, recebe um aviso quando uma verificação encontra uma vaga num programa que você acompanha. Defina lembretes para apps instalados e escreva notas pessoais.
> • Acompanhe a verificação ou deixe que ela continue em segundo plano. O resumo mostra as mudanças. O histórico fica no celular por app e conta. Sair da conta apaga os resultados e o histórico de todas as contas.
>
> PRIVACIDADE
> Sem anúncios, análise de uso ou telemetria. Código aberto (Apache 2.0). O BetaScout nunca envia a lista completa dos seus apps nem suas participações ao servidor do catálogo.
> • Download do catálogo. O BetaScout atualiza o catálogo pelo servidor do projeto. Você pode mudar o endereço em Configurações avançadas.
> • Login opcional com o Google e páginas de teste. O Google vê cada app que o BetaScout verifica com sua conta. Normalmente são quase todos os apps instalados e todos os acompanhados neste aparelho, inclusive os adicionados sem login ou com outra conta.
> • A pesquisa opcional no Google Play vem desativada. A partir de três caracteres, os termos vão para o Google sem sua conta após uma pausa de um segundo na digitação ou ao tocar na tecla de pesquisa do teclado. Os links do Play são processados localmente e nunca enviados como termos de pesquisa.
> • O compartilhamento de descobertas vem desativado. Se você ativá-lo, apenas os nomes dos pacotes de apps instalados com programas beta que ainda não estão no catálogo vão para o servidor escolhido, inclusive os encontrados antes de ativar o compartilhamento.
> Os links abertos no Play, no navegador ou em outro app, inclusive os de apoio e do Instagram, seguem as configurações de privacidade desse app.
>
> IDIOMAS
> Inglês, espanhol, alemão, francês, italiano, português do Brasil e finlandês.
>
> BOM SABER
> O catálogo e os lembretes funcionam sem login. Enquanto você estiver com o login feito, o BetaScout verifica os apps automaticamente em segundo plano conforme a própria programação. Fazer login nas configurações inicia uma verificação. Se você pular a primeira verificação completa, os apps serão verificados aos poucos. A leitura automática das páginas de teste é uma área cinzenta nos termos do Google. Não se pode descartar um pequeno risco para sua conta.

## Screenshot checklist (`store-assets/`, 1080×2400 PNG)

1. `01-main.png` — front page: open-betas rail + tabs with counts + app rows
2. `02-detail-open.png` — detail screen with the green "Beta is open" hero
3. `03-detail-full.png` — detail screen of a full program (watch suggestion)
4. `04-watchlist.png` — watchlist with a couple of watched apps
5. `05-settings.png` — settings screen (crop or avoid the account email!)

Capture: `adb exec-out screencap -p > store-assets/01-main.png` with the app
in the dark theme (brand look). Do not commit shots that show a personal
email address.

## Release channel notes

- Upload the **release APK from the GitHub release** (same signing key every
  time — the key lives in `betascout-release.keystore`, backed up).
- Aptoide: developer console upload; the anti-malware scan may take a while
  before the "Trusted" badge appears.
- Versioning: store versions must follow the GitHub releases (versionCode
  monotonically increasing).
