cmake_minimum_required(VERSION 3.25)

project(DroidFS)

option(GOCRYPTFS "build libgocryptfs" ON)
option(CRYFS "build libcryfs" ON)

add_library(memfile SHARED src/main/native/memfile.c)
target_link_libraries(memfile log)

if (GOCRYPTFS)
	add_library(gocryptfs SHARED IMPORTED)
	set_target_properties(
		gocryptfs
		PROPERTIES IMPORTED_LOCATION
		${PROJECT_SOURCE_DIR}/libgocryptfs/build/${ANDROID_ABI}/libgocryptfs.so
	)
	add_library(gocryptfs_jni SHARED src/main/native/gocryptfs_jni.c)
	target_include_directories(gocryptfs_jni PRIVATE ${PROJECT_SOURCE_DIR}/libgocryptfs/build/${ANDROID_ABI})
	target_link_libraries(gocryptfs_jni gocryptfs)
endif()

if (CRYFS)
	add_subdirectory(${PROJECT_SOURCE_DIR}/libcryfs)
	add_library(cryfs_jni SHARED src/main/native/libcryfs.c)
	target_link_libraries(cryfs_jni libcryfs-jni)
endif()