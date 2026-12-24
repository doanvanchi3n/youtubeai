"""Chạy được không cần torch/transformers hay file trọng số PhoBERT."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from app import create_app
from app.services import sentiment_service


def test_app_starts_and_reports_health():
    response = create_app("testing").test_client().get("/health")
    assert response.status_code == 200
    assert response.get_json()["status"] == "healthy"


class TokenizerStub:
    """Ghi lại văn bản được đưa vào tokenizer rồi dừng, để không cần model thật."""

    def __call__(self, text, **kwargs):
        self.seen = text
        raise RuntimeError("stop before inference")


def make_service():
    service = sentiment_service.SentimentService()
    service.tokenizer = TokenizerStub()
    return service


RAW = "Video RẤT Hay   xem tại https://example.com/a nhé"
NORMALIZED = "video rất hay xem tại nhé"


def test_single_text_is_normalized_like_training_data():
    service = make_service()
    service._analyze_phobert(RAW)
    assert service.tokenizer.seen == NORMALIZED


def test_batch_is_normalized_but_returns_original_text():
    service = make_service()
    results = service._analyze_batch_internal([RAW])
    assert service.tokenizer.seen == [NORMALIZED]
    assert results[0]["text"] == RAW
