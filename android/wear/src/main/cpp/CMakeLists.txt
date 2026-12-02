cmake_minimum_required(VERSION 3.22.1)

project("wear_anc_hook")
set(CMAKE_CXX_STANDARD 17)

# Снимает запрет на скрытые API для своего процесса.
# Без этого конструктор BluetoothSocket (классический L2CAP) недоступен.
add_library(wear_anc_hook SHARED
        hidden_api.cpp
)

target_compile_options(wear_anc_hook PRIVATE -O2 -fvisibility=hidden)

target_link_libraries(wear_anc_hook
        android
        log
)
