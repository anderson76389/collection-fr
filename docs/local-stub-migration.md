# Migration des API locales

## Modules locaux de compilation

Les révisions exactes de l'API 1.4 et de l'API 1.6 sont également conservées
sous `stubs/v14` et `stubs/v16`, compilées dans les modules Gradle
`:stub:v14` et `:stub:v16`. La classe factice `android.content.Context`
est remplacée à la compilation par la classe officielle du SDK Android.
Les classes stubs restent des dépendances compileOnly : elles ne sont pas
censées entrer dans les APK/JAR distribués.

La sélection de l'API par extension et les numéros Android, noms de paquets,
identifiants de sources et signatures de publication restent inchangés.
Les AAR originaux sont conservés comme référence et solution de repli :
`./gradlew -PcollectionFr.useArchivedApi=true ...`.
Ce repli utilise uniquement le dépôt Maven local, jamais JitPack pour ces API.

Il ne s'agit pas d'une chaîne Android totalement hors ligne : les autres
bibliothèques, le SDK, Gradle et les services de publication doivent rester
disponibles ou être sauvegardés séparément. Les classes de Mihon sont fournies
par l'application hôte au moment de la lecture.
