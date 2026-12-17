FROM python:3.13-slim
WORKDIR /app
COPY server/server.py .
CMD ["python", "-u", "server.py"]
