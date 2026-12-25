#!/usr/bin/env python3
"""Siapkan model Tutur untuk sherpa-onnx saat CI.

Model rilis faisalburhanudin/tutur v1 (CC BY 4.0) tidak punya
metadata ONNX dan tokens-nya memuat 5 token diftong multi-karakter
yang tidak didukung frontend sherpa. Script ini, persis seperti
contoh suara yang dipilih user (D = speaker 2):
1. menambah metadata (model_type, comment, language, voice,
   has_espeak, n_speakers, sample_rate),
2. menulis tokens.txt dari phoneme_id_map tanpa token diftong itu
   (diftong dibaca sebagai dua fonem terpisah).
Checksum model/json diverifikasi di workflow sebelum script jalan.
"""
import json
import sys
from pathlib import Path

import onnx

DIPHTHONGS = {"aɪ", "aʊ", "ɔɪ", "eɪ", "oʊ"}
METADATA = {
    "model_type": "vits",
    "comment": "piper",
    "language": "Indonesian",
    "voice": "id",
    "has_espeak": "1",
    "n_speakers": "4",
    "sample_rate": "22050",
}


def main(model_in: str, config_in: str, out_dir: str) -> None:
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)

    model = onnx.load(model_in)
    existing = {p.key for p in model.metadata_props}
    for key, value in METADATA.items():
        if key not in existing:
            prop = model.metadata_props.add()
            prop.key = key
            prop.value = value
    onnx.save(model, out / "tutur.onnx")

    config = json.loads(Path(config_in).read_text())
    phoneme_map = config["phoneme_id_map"]
    lines = []
    for phoneme, ids in sorted(phoneme_map.items(), key=lambda kv: kv[1][0]):
        if phoneme in DIPHTHONGS:
            continue
        lines.append(f"{phoneme} {ids[0]}")
    (out / "tokens.txt").write_text("\n".join(lines) + "\n")
    print(f"tutur siap: {out}/tutur.onnx, {len(lines)} token")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3])
