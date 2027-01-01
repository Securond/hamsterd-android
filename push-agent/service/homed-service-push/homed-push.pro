include(../homed-common/homed-common.pri)

TARGET = homed-push
OBJECTS_DIR = $$OUT_PWD/obj
MOC_DIR = $$OUT_PWD/obj

HEADERS += \
    controller.h

SOURCES += \
    controller.cpp
