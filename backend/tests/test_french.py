"""Französisch als dritte Sprache der Hörbücher: Treffer, Ankunftsprüfung, Titel und Sprachpaare."""
from abw import audible, scoring, titles, verify
from abw.scoring import score

FR2 = dict(title="Les Disparus du Clairdelune", author="Christelle Dabos", series="La Passe-miroir", sequence="2", lang="fr", runtime_min=900)
SIB = ["Les Fiancés de l'hiver", "Les Disparus du Clairdelune", "La Mémoire de Babel", "La Tempête des échos"]
EN1 = dict(title="Dungeon Crawler Carl", author="Matt Dinniman", series="Dungeon Crawler Carl", sequence="1", lang="en", runtime_min=810)


def result(book, title, size=1_000_000_000, sib=SIB):
    r = score(book, {"title": title, "size": size}, sib)
    return r["verdict"], [x["text"] for x in r["reasons"]]


def test_franzoesischer_release_ist_fuer_franzoesisches_buch_keine_fremdsprache():
    v, why = result(FR2, "Christelle Dabos - La Passe-miroir T02 - Les Disparus du Clairdelune [FRENCH] m4b")
    assert v == "sicher", why
    assert "Als französisch gekennzeichnet" in why and not any(w.startswith("Andere Sprache") for w in why)
    v, why = result(FR2, "Christelle.Dabos-La.Passe-miroir.Tome.2.Les.Disparus.du.Clairdelune-AUDIOBOOK-FR-2019")
    assert v == "sicher", why


def test_andere_sprachen_fuer_franzoesisches_buch():
    _, why = result(FR2, "Christelle Dabos - Die Spiegelreisende 2 - Die Verschwundenen vom Mondscheinpalast (Hörbuch, ungekürzt, German)")
    assert any("Deutsche Ausgabe" in w or "Titel passt nicht" in w for w in why)
    _, why = result(FR2, "Christelle Dabos - La Passe-miroir T02 - Les Disparus du Clairdelune Svensk Utgaava")
    assert "Andere Sprache: Schwedisch" in why


def test_franzoesischer_release_fuer_englisches_buch_verworfen():
    assert result(EN1, "Matt Dinniman - Dungeon Crawler Carl 01 FRENCH")[0] == "verworfen"
    assert result(EN1, "Matt Dinniman - Dungeon Crawler Carl, Book 1 [VF] Livre audio")[0] != "sicher"


def test_franzoesische_bandangaben():
    assert "2" in scoring.numbers("La Passe-miroir T02 Les Disparus")
    assert "3" in scoring.numbers("La Passe-miroir, Tome 3")
    assert scoring.span("La Passe-miroir Tomes 1 a 4") == (1, 4)
    assert scoring.edition_marker("Harry Potter (lu par Bernard Giraudeau)") == "Bernard Giraudeau"
    v, why = result(FR2, "Christelle Dabos - La Passe-miroir T02 - Les Disparus du Clairdelune (version abrégée)")
    assert "Gekürzte Fassung" in why and v != "sicher"


def test_ansage_auf_franzoesisch():
    assert "2" in verify.spoken_numbers("La Passe-miroir, tome deux. Les Disparus du Clairdelune")
    assert verify.LANG_NAME["fr"] == "Französisch"


def test_titel_ohne_franzoesische_bandangabe():
    assert titles.ONLY_NUMBER.match("Tome 3")
    assert titles.EDITION.search("Les Fiancés de l'hiver (intégral)")


def test_auto_link_sucht_franzoesisch_nur_mit_bibliothek(monkeypatch):
    from abw import config
    monkeypatch.setattr(config, "LANGS", ["en", "de"])
    assert audible._others("en") == ["de"] and audible._others("fr") == ["en"] and audible._others("de") == ["en"]
    monkeypatch.setattr(config, "LANGS", ["en", "de", "fr"])
    assert audible._others("en") == ["de", "fr"]


def test_sprachpaar_mit_franzoesischer_uebersetzung():
    tr = {"e": {"lang": "fr", "name": "Le Fléau [The Stand]"}, "rt": {1: 1200, 2: 1100}, "total": 2300, "count": 2}
    en = {"e": {"lang": "en", "name": "The Stand"}, "rt": {1: 1000, 2: 1000}, "total": 2000, "count": 2}
    pts, why = audible.pair_score(tr, en)
    assert pts >= audible.PAIR_MIN and "Originaltitel «The Stand» steht im französischen Namen" in why
