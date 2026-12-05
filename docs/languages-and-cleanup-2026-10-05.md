# Nettoyage et langues — 5 octobre 2026

Suppression des neuf modules demandés : `bigsolo`, `chaostrad`, `lesporoiniens`, `sushiscan`, `sirenscansfr`, `scanr`, `mangakawaii`, `mangahubfr`, `mangacorporation`.

Ces modules ne faisaient pas partie des 16 APK publiés. `sushiscanfr` (Sushiscan.net), `scanreader`, les bibliothèques partagées et les outils de compilation sont conservés. Une suppression du code GitHub ne désinstalle pas un ancien APK déjà présent sur le téléphone.

## Français et multilingue dans Mihon


Dans Mihon 0.20.4, deux choses sont distinctes :


Il serait incorrect de remplacer artificiellement `fr` par `all` dans l’index : cela ne changerait pas la langue réelle de l’APK et pourrait désynchroniser l’affichage.


Le comportement de TachiyomiSY peut différer ; la version exacte et l’écran du filtre sont nécessaires pour diagnostiquer une différence persistante.

Références du code vérifié :

- https://github.com/mihonapp/mihon/blob/v0.20.4/data/src/main/java/mihon/data/extension/model/NetworkExtensionStore.kt
- https://github.com/mihonapp/mihon/blob/v0.20.4/app/src/main/java/eu/kanade/domain/extension/interactor/GetExtensionLanguages.kt
