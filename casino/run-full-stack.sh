#!/usr/bin/env bash
# Full-stack runner for online-casino/casino
# Usage: ./run-full-stack.sh [backend|frontend|all|stop]

set -euo pipefail

PROJECT_ROOT="/Users/gnovoab/Development/ai-engineering-playbook/projects/online-casino/casino"
BACKEND_DIR="$PROJECT_ROOT/backend"
FRONTEND_DIR="$PROJECT_ROOT/frontend"

# Colima Docker socket for TestContainers
export DOCKER_HOST="unix:///Users/gnovoab/.colima/default/docker.sock"
export TESTCONTAINERS_RYUK_DISABLED="true"

function start_postgres() {
    echo "🐘 Starting PostgreSQL..."
    cd "$PROJECT_ROOT"
    docker-compose up -d postgres
    echo "⏳ Waiting for PostgreSQL to be healthy..."
    until docker-compose exec -T postgres pg_isready -U casino -d casino >/dev/null 2>&1; do
        sleep 1
    done
    echo "✅ PostgreSQL is ready"
}

function run_backend() {
    echo "🚀 Starting Backend (Spring Boot)..."
    cd "$BACKEND_DIR"
    ./gradlew bootRun
}

function run_frontend() {
    echo "🌐 Starting Frontend (Vite)..."
    cd "$FRONTEND_DIR"
    npm run dev
}

function run_tests_backend() {
    echo "🧪 Running Backend Tests..."
    cd "$BACKEND_DIR"
    ./gradlew test
}

function run_tests_frontend() {
    echo "🧪 Running Frontend Tests..."
    cd "$FRONTEND_DIR"
    npm run test:coverage
}

function run_check_backend() {
    echo "✅ Running Backend Quality Gates..."
    cd "$BACKEND_DIR"
    ./gradlew check
}

function run_check_frontend() {
    echo "✅ Running Frontend Quality Gates..."
    cd "$FRONTEND_DIR"
    npm run check
}

function stop_all() {
    echo "🛑 Stopping all services..."
    cd "$PROJECT_ROOT"
    docker-compose down
    pkill -f "gradlew.*bootRun" 2>/dev/null || true
    pkill -f "vite" 2>/dev/null || true
    echo "✅ All stopped"
}

case "${1:-all}" in
    postgres)
        start_postgres
        ;;
    backend)
        start_postgres
        run_backend
        ;;
    frontend)
        run_frontend
        ;;
    all)
        start_postgres
        # Run backend in background
        run_backend &
        BACKEND_PID=$!
        # Run frontend in background
        run_frontend &
        FRONTEND_PID=$!
        echo "🎯 Backend PID: $BACKEND_PID"
        echo "🎯 Frontend PID: $FRONTEND_PID"
        echo "📋 Press Ctrl+C to stop both"
        wait $BACKEND_PID $FRONTEND_PID
        ;;
    test-backend)
        start_postgres
        run_tests_backend
        ;;
    test-frontend)
        run_tests_frontend
        ;;
    check-backend)
        start_postgres
        run_check_backend
        ;;
    check-frontend)
        run_check_frontend
        ;;
    check-all)
        start_postgres
        run_check_backend
        run_check_frontend
        ;;
    stop)
        stop_all
        ;;
    *)
        echo "Usage: $0 [postgres|backend|frontend|all|test-backend|test-frontend|check-backend|check-frontend|check-all|stop]"
        exit 1
        ;;
esac