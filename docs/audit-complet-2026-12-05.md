# Audit des 29 extensions — 5 décembre 2026

## Périmètre et preuves

APK publiés à la release `6a6fef0`, Mihon 0.21.3, émulateur Android 35. Les six groupes du [premier audit intégral](https://github.com/anderson76389/collection-fr/actions/runs/47483302843) ont installé les 29 APK signés. Les résultats ci-dessous sont extraits des rapports finaux et des états d'interface des deux groupes interrompus. Aucun test ne prouve que toutes les œuvres ni toutes les pages d'un site fonctionnent. Les conditions réseau des runners peuvent différer du téléphone.

| Source | Catalogue | Chapitres / lecteur | Conclusion |
|---|---|---|---|
| AnimeSama | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Asura Scans | Populaire, récents, recherche OK | Fiche échantillon : 0 chapitre | Retester une autre œuvre |
| Astral-Manga | Refus Cloudflare | Non testé | Accès bloqué sur runner |
| Banchan Scan | Refus Cloudflare | Non testé | Accès bloqué sur runner |
| BDplus | Populaire, récents, recherche OK | 46 chapitres annoncés, sélection échouée | Test à corriger |
| Blossom Scans | Refus Cloudflare | Non testé | Accès bloqué sur runner |
| CosplayTele | Catalogue, recherche et fiche accessibles | Pas de chapitre sélectionné dans les traces | Incomplet |
| Dassou Scan | Aucun résultat au premier catalogue | Émulateur déconnecté | Inconclusif |
| Flame Comics | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Hentai Origines | APK installé | Émulateur arrêté avant essai | Non testé |
| Hive Scans | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Lelmanga | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Manga Ball | HTTP 403 | Non testé | Accès bloqué sur runner |
| MangaDex | Populaire, récents et fiche accessibles | Pas de chapitre sélectionné dans les traces | Incomplet |
| Mangakawaii | Catalogue et recherche accessibles | Fiche échantillon : 0 chapitre | Retester une autre œuvre |
| Manga-Scantrad | HTTP 403 | Non testé | Accès bloqué sur runner |
| Mangas-Origines.fr | HTTP 403 | Non testé | Accès bloqué sur runner |
| Olympus Scanlation | Populaire, récents, recherche OK | Fiche échantillon : 0 chapitre | Retester une autre œuvre |
| Ortega Scans | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Pantheon Scan | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Poseidon Scans | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Aniverse | HTTP 403 | Non testé | Accès bloqué sur runner |
| Rimu Scans | HTTP 403 | Non testé | Accès bloqué sur runner |
| SayManhwa | Erreur DNS saymanhwa.com | Non testé | Vérifier le domaine |
| Scan-Manga | HTTP 404 | Échec de lecture lors de l'audit précédent | Défaillance constatée |
| Scan Reader | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Scan VF | Populaire, récents, recherche OK | Lecteur ouvert | Images non validées |
| Solaris Scans | HTTP 403 | Non testé | Accès bloqué sur runner |
| Webtoons.com | Populaire, récents, recherche OK | 10 chapitres annoncés, sélection échouée | Test à corriger |

**Bilan :** 9 lecteurs ouverts sans exception détectée ; 7 catalogues accessibles sans lecture confirmée ; 11 accès bloqués ou indisponibles ; 2 essais incomplets avant confirmation du catalogue.

## Défauts du premier banc de test

- Le dialogue système « Viewing full screen / Got it » masque le lecteur sur les captures et les états d'interface. L'ouverture de l'activité Android ne valide donc ni le nombre de pages ni le rendu des images.
- Le groupe 3 a été interrompu par une erreur Unicode dans la sortie ADB.
- Le groupe 2 a perdu la connexion à l'émulateur ; l'extension suivante n'a pas été visitée.
- La reconnaissance des chapitres était limitée aux libellés français/anglais et à une seule œuvre. Les albums BD, épisodes et chapitres espagnols peuvent être omis.
- Les délais du script incluent l'interrogation de l'interface et ne constituent pas un benchmark de fluidité.

## Correctifs apportés au banc de test

Décodage robuste des sorties ADB, checkpoints individuels, groupes réduits à trois sources, désactivation du plein écran sur l'émulateur uniquement, fermeture du dialogue système s'il subsiste, choix de plusieurs œuvres si nécessaire, reconnaissance des chapitres/épisodes/albums et collecte des compteurs de pages. Un compteur disponible valide uniquement la présence d'une liste de pages. Le rendu et la qualité des couvertures doivent encore être revus ; aucun contenu des sources classées mixtes ou adultes n'est capturé en image par le script.

Aucun code d'extension ni aucune signature ne sont modifiés. Aucun retrait supplémentaire n'est justifié par un seul refus HTTP ou une panne DNS observée sur un runner. Le README public reste inchangé.
