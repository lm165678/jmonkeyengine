#pragma once
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <cwchar>
#include <cmath>
#include <cstdio>
#include <utility>
#include <new>
#include <algorithm>
#include <mutex>
#include <string>
#include <locale>
#include <cerrno>

#define _countof(array) (sizeof(array) / sizeof((array)[0]))
#define sprintf_s std::snprintf

template<class T>
int copyName(T* out, size_t size, const T* value)
{
    if (!size || !out || !value) {
        return EINVAL;
    }
    const size_t count = std::char_traits<T>::length(value);
    if (count >= size) {
        out[0] = 0;
        return ERANGE;
    }
    std::char_traits<T>::copy(out, value, count + 1);
    return 0;
}

inline int wcscpy_s(wchar_t* out, size_t size, const wchar_t* value)
{
    return copyName(out, size, value);
}

template<size_t Size>
int wcscpy_s(wchar_t (&out)[Size], const wchar_t* value)
{
    return copyName(out, Size, value);
}

inline int strcpy_s(char* out, size_t size, const char* value)
{
    return copyName(out, size, value);
}
