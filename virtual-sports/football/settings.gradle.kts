rootProject.name = "virtual-sports-football"

include(":engine", ":sportsbook")
project(":engine").projectDir = file("engine/backend")
project(":sportsbook").projectDir = file("sportsbook/backend")
