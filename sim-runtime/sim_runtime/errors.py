"""Errors shared by the HTTP layer; no ROS imports, so pure-Python modules can use them."""

from http import HTTPStatus


class RequestError(Exception):
    """Turned into {"ok": false, "error": ...} with the given HTTP status."""

    def __init__(self, status: HTTPStatus, message: str):
        super().__init__(message)
        self.status = status
