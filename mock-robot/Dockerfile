FROM python:3.12-slim
WORKDIR /app
COPY mock_robot.py .
USER nobody
EXPOSE 8090
HEALTHCHECK --interval=10s --timeout=2s CMD python -c "import urllib.request; urllib.request.urlopen('http://localhost:8090/healthz')"
CMD ["python", "-u", "mock_robot.py"]
