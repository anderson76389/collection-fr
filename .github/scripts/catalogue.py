"""Single source of truth for the published and permanently retired extensions.

To retire a source: delete its module and logo, move its slug from
EXPECTED_MODULES to RETIRED_SLUGS and record its source IDs. Every other script
and workflow derives its package list and expected count from this file.
"""
import re

EXPECTED_MODULES = {
    "src/all/asurascans",
    "src/all/flamecomics",
    "src/all/hivescans",
    "src/all/mangadex",
    "src/all/olympusscanlation",
    "src/fr/animesama",
    "src/fr/astralmanga",
    "src/fr/bdplus",
    "src/fr/blossomscans",
    "src/fr/dassouscan",
    "src/fr/hentaiorigines",
    "src/fr/lelmanga",
    "src/fr/mangaball",
    "src/fr/mangakawaii",
    "src/fr/mangascantrad",
    "src/fr/mangasoriginesfr",
    "src/fr/ortegascans",
    "src/fr/pantheonscan",
    "src/fr/poseidonscans",
    "src/fr/raijinscans",
    "src/fr/rimuscans",
    "src/fr/scanvf",
    "src/fr/webtoons",
}
EXPECTED_COUNT = len(EXPECTED_MODULES)

# These packages are permanently excluded, independent of their source directory.
RETIRED_SLUGS = {
    "manhuarm", "epsilonscan", "softepsilonscan", "bananascan", "crunchyscan",
    "crunchyscanunoriginal", "harmonyscan", "harmonyscans", "japscan",
    "sushiscan", "sushiscanfr", "phenixscans", "scanreader", "banchanscan",
    "solarisscans", "cosplaytele", "saymanhwa", "scanmanga",
}
RETIRED_PACKAGES = {
    f"eu.kanade.tachiyomi.extension.{language}.{slug}"
    for language in ("all", "fr", "en", "es")
    for slug in RETIRED_SLUGS
}
RETIRED_SOURCE_IDS = {
    "7395748658970167454", "1085765242853690038", "1172624746268381921",
    "8537659881437820380", "6450715347254021327", "8593333389489308586",
    "2062108502806113139",
}

# Release files of retired sources. Hyphens inside a slug are optional because
# older releases used names such as "scan-reader" or "solaris-scans".
RETIRED_ASSET = re.compile(
    r"(?i)^(?:MAKOFF-|tachiyomi-)(?:(?:all|fr|en|es)\.)?(?:"
    + "|".join("-?".join(slug) for slug in sorted(RETIRED_SLUGS))
    + r")-v\d+(?:\.\d+)+\.(?:apk|jar)$"
)
