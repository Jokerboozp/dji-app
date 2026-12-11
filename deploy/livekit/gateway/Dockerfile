FROM node:22-alpine AS console_vendor
WORKDIR /console
COPY console/package.json ./
RUN npm install --omit=dev --no-audit --no-fund

FROM python:3.13-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt
COPY app ./app
COPY --from=console_vendor /console/node_modules/livekit-client/dist/livekit-client.umd.min.js ./app/static/livekit-client.umd.min.js
EXPOSE 8090
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8090"]
