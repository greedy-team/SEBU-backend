# /// script
# requires-python = ">=3.11,<3.14"
# dependencies = [
#   "huggingface-hub==0.36.0",
#   "numpy==2.2.6",
#   "onnxruntime==1.23.2",
#   "tokenizers==0.22.2",
# ]
# ///
"""Local CPU inference for SEBU's news-field comparison."""

import argparse
import hashlib
import json
from http.server import BaseHTTPRequestHandler, HTTPServer
from time import perf_counter

import numpy as np
import onnxruntime as ort
from huggingface_hub import hf_hub_download
from tokenizers import Tokenizer

MODEL = "Xenova/multilingual-e5-small"
REVISION = "761b726dd34fb83930e26aab4e9ac3899aa1fa78"
WEIGHTS = "onnx/model_quantized.onnx"
MAX_TOKENS = 512


class FieldRanker:
    def __init__(self, minimum_score):
        self.minimum_score = minimum_score
        tokenizer_path = hf_hub_download(MODEL, "tokenizer.json", revision=REVISION, token=False)
        weights_path = hf_hub_download(MODEL, WEIGHTS, revision=REVISION, token=False)
        self.tokenizer = Tokenizer.from_file(tokenizer_path)
        self.tokenizer.no_padding()
        self.tokenizer.no_truncation()
        self.start = self.tokenizer.token_to_id("<s>")
        self.end = self.tokenizer.token_to_id("</s>")
        self.pad = self.tokenizer.token_to_id("<pad>")
        options = ort.SessionOptions()
        options.intra_op_num_threads = 4
        options.inter_op_num_threads = 1
        self.session = ort.InferenceSession(weights_path, options, providers=["CPUExecutionProvider"])
        self.input_names = {item.name for item in self.session.get_inputs()}
        self.catalog = ()
        self.catalog_vectors = None
        self.catalog_sha256 = None

    def _embed(self, sequences):
        batches = []
        for first in range(0, len(sequences), 32):
            batch = sequences[first:first + 32]
            width = max(map(len, batch)) + 2
            ids = np.full((len(batch), width), self.pad, dtype=np.int64)
            mask = np.zeros_like(ids)
            for row, tokens in enumerate(batch):
                wrapped = [self.start, *tokens, self.end]
                ids[row, :len(wrapped)] = wrapped
                mask[row, :len(wrapped)] = 1
            inputs = {"input_ids": ids, "attention_mask": mask}
            if "token_type_ids" in self.input_names:
                inputs["token_type_ids"] = np.zeros_like(ids)
            states = self.session.run(["last_hidden_state"], inputs)[0]
            pooled = (states * mask[:, :, None]).sum(axis=1) / mask.sum(axis=1, keepdims=True)
            batches.append((pooled / np.linalg.norm(pooled, axis=1, keepdims=True)).astype(np.float32))
        return np.concatenate(batches)

    def _index_catalog(self, catalog):
        if self.catalog == catalog:
            return None
        started = perf_counter()
        encodings = self.tokenizer.encode_batch(
            ["passage: " + name for _, name in catalog], add_special_tokens=False
        )
        vectors = self._embed([encoding.ids[:MAX_TOKENS - 2] for encoding in encodings])
        serialized = json.dumps(catalog, ensure_ascii=False, separators=(",", ":"))
        self.catalog_vectors = vectors
        self.catalog_sha256 = hashlib.sha256(serialized.encode("utf-8")).hexdigest()
        self.catalog = catalog
        return round((perf_counter() - started) * 1000)

    def rank(self, title, body, catalog, limit=3, threshold=None):
        threshold = self.minimum_score if threshold is None else threshold
        catalog_ms = self._index_catalog(catalog)
        started = perf_counter()
        header = self.tokenizer.encode(f"query: {title}\n", add_special_tokens=False).ids[:80]
        body_tokens = self.tokenizer.encode(body, add_special_tokens=False).ids
        window = MAX_TOKENS - len(header) - 2
        chunks = [
            header + body_tokens[first:first + window]
            for first in range(0, len(body_tokens), window)
        ] or [header]
        document = self._embed(chunks).mean(axis=0)
        document /= np.linalg.norm(document)
        scores = (self.catalog_vectors @ document).clip(-1, 1)
        order = sorted(range(len(catalog)), key=lambda index: (-scores[index], catalog[index][0]))
        return {
            "model": MODEL,
            "revision": REVISION,
            "minimumScore": threshold,
            "candidateCount": len(catalog),
            "catalogSha256": self.catalog_sha256,
            "catalogBuildMs": catalog_ms,
            "searchMs": round((perf_counter() - started) * 1000),
            "articleChunks": len(chunks),
            "matches": [
                {"id": catalog[index][0], "score": round(float(scores[index]), 6)}
                for index in order[:limit] if scores[index] >= threshold
            ],
        }


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path not in ("/rank", "/rank-labs"):
            self._reply(404, {"error": "Unknown route"})
            return
        if self.headers.get_content_type() != "application/json":
            self._reply(415, {"error": "Expected application/json"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 2_000_000:
                raise ValueError("Invalid length")
            payload = json.loads(self.rfile.read(length))
            title, body = payload["title"], payload["body"]
            catalog = tuple((row["id"], row["name"]) for row in payload["candidates"])
            if not isinstance(title, str) or not isinstance(body, str) or not body.strip():
                raise ValueError("Invalid article")
            if not catalog or any(type(key) is not int or not isinstance(name, str) for key, name in catalog):
                raise ValueError("Invalid candidate catalog")
        except (ValueError, KeyError, TypeError):
            self._reply(400, {"error": "Invalid rank request"})
            return
        options = {"limit": 20, "threshold": -1} if self.path == "/rank-labs" else {}
        self._reply(200, self.server.ranker.rank(title, body, catalog, **options))

    def _reply(self, status, value):
        data = json.dumps(value, allow_nan=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--minimum-score", type=float, default=0.80)
    args = parser.parse_args()
    if not 0 <= args.minimum_score <= 1:
        parser.error("--minimum-score must be between 0 and 1")
    with HTTPServer(("127.0.0.1", 18081), Handler) as server:
        server.ranker = FieldRanker(args.minimum_score)
        print(f"SEBU embedding worker ready on {server.server_address}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
