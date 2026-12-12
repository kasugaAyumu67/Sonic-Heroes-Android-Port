# Wrapper: the game (and SDL3 through Aurora) is built from the repo root.
# Produces libmain.so, which SDLActivity loads (android.app.lib_name = "main").
cmake_minimum_required(VERSION 3.25)
project(SonicHeroesAndroid LANGUAGES C CXX)

set(ANDROID TRUE)  # Gradle's toolchain sets ANDROID already; kept explicit for clarity
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../.. ${CMAKE_BINARY_DIR}/game)
