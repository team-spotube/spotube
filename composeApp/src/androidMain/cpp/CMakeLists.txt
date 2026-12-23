# Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
#
# This program is free software: you can redistribute it and/or modify
# it under the terms of the GNU Affero General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# This program is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
# GNU Affero General Public License for more details.
#
# You should have received a copy of the GNU Affero General Public License
# along with this program.  If not, see <https://www.gnu.org/licenses/>.

cmake_minimum_required(VERSION 3.22.1)
project(spotube_oboe LANGUAGES CXX)

find_package(oboe REQUIRED CONFIG)
find_library(log-lib log)

add_library(spotube_oboe SHARED
    OboeAudioBridgeSink.cpp
)

target_compile_features(spotube_oboe PRIVATE cxx_std_17)

target_compile_options(spotube_oboe PRIVATE
    -O3
    -Wall
    -Wextra
    -Wno-unused-parameter
)

target_link_options(spotube_oboe PRIVATE
    "-Wl,-z,max-page-size=16384"
)

target_link_libraries(spotube_oboe
    PRIVATE
    oboe::oboe
    ${log-lib}
)
