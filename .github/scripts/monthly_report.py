"""Summarize only the selected stages and errors, never raw Android logs."""
import html
import json
import os
from pathlib import Path

LABELS = {
    "no_visible_chapter": "Aucun chapitre visible",
    "no_manga_card_available": "Catalogue inaccessible ou vide",
    "reader_not_open_or_closed_after_error": "Ouverture du lecteur en échec",
    "reader_open_no_page_counter": "Compteur de pages absent",
    "audit_infrastructure_error": "Erreur de l’émulateur",
    "source_not_visible": "Source introuvable dans Mihon",
    "test_environment_navigation_failed": "Navigation de test interrompue",
    "audit_started": "Test interrompu",
}
SUCCESS = "page_list_available_requires_visual_review"


def describe(record):
    if not record:
        return "Résultat manquant"
    status = record.get("status")
    details = []
    for stage, message in record.get("stage_errors", {}).items():
        text = html.escape(" ".join(message.split())[:150]).replace("|", "&#124;")
        details.append(f"{stage} — {text}")
    if status != SUCCESS:
        details.insert(0, LABELS.get(status, "Test incomplet"))
    return " · ".join(details)


def main():
    batches = json.loads(os.environ.get("BATCHES") or "[]")
    problems = []
    total = 0
    readers = 0
    for batch in batches:
        path = Path("reports") / f"published-source-audit-{batch['batch']}" / "result.json"
        records = {}
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            if data.get("index_ref") == os.environ["INDEX_REF"]:
                records = {r["source"]: r for r in data["sources"]}
        except (OSError, ValueError, KeyError):
            pass
        for slug in batch["sources"].split(","):
            total += 1
            record = records.get(slug, {})
            readers += record.get("status") == SUCCESS
            reason = describe(record)
            if reason:
                problems.append(f"| {slug} | {reason} |")
    lines = ["# Contrôle des extensions Mihon", ""]
    if not total:
        lines.append("Échec de préparation du catalogue. Voir le journal du lot de préparation.")
    else:
        lines.extend([f"Compteur de pages détecté pour {readers}/{total} extensions. "
                      "Le rendu des images reste à vérifier visuellement.", "",
                      f"Index testé `{os.environ['INDEX_REF']}`", ""])
        if problems:
            lines.extend(["| Source | Erreur ou point à vérifier |", "|---|---|", *problems])
        else:
            lines.append("Aucune erreur détectée sur les étapes contrôlées.")
    report = "\n".join(lines) + "\n"
    Path("rapport-mihon.md").write_text(report, encoding="utf-8")
    print(report)
    if not total or problems:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
