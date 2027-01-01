find_package(Qt6 6.12.0 EXACT REQUIRED COMPONENTS Test)
qt_add_executable(robot robot.cpp)
target_link_libraries(robot PRIVATE context_window context_windowplugin Qt6::Test)
