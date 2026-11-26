package com.opendroid.ai.core.life.ears

import java.util.Base64

/** Archives made with Python's bz2 and tarfile modules (bzip2 1.0.8), for the readers' tests. */
internal object EarsFixtures {

    /** A 165,190-byte payload (see [payload]) compressed at level 1: two blocks. */
    val PAYLOAD_BZ2: ByteArray = Base64.getDecoder().decode(
            "QlpoMTFBWSZTWT8bTW0AdEzZgEAQQAB/8D////BgE78eAQAIQCEBCAQgIQEID2MYwhAAAAAADADDI000yMJkYJoDBhkaaaZGEyME" +
            "0BgopQ//1VT3v1VVGgAAAART0Mj/VKqoAA0NAAMMjTTTIwmRgmgMEb1VIn+k3qqqgNMQGQ2psk+/wySZMyT9+STJmSf75JMmZJ+2" +
            "STJmSfyySZMyT9skmTMk+5JMmZJ+mSTJmSMkmTMk/TJJkzJP45JMmZJ3Jn+DP8f8v8/3f6fv/hu7u7v8fcmdQAu7u7t6PoTAC7u7" +
            "u3o+hMALu7u7ej6EwAu7u7t6PoTAC7u7u3o+hMALu7u7ej6EwAu7u7t6PoTAC7u7u3o+hMALu7u7EgHkAHkoAHkgHTQCxsCg4DgK" +
            "DZX7ruorMzMw8kA6aAWNgUHAcBQbAsaAd9n30TP30TP30TP30TP32EmEmEmEmEmKzy2227u7u7e9yYEyYSYSYSYSYSYSYSYXy/Lb" +
            "bebu7u33JnUmEmEmEmEmEmEmEmEmF8y37bbec3d3b7kzqTCTCTCTCTCTCTCTCTC+Zbfy23nObu7fcmdSYSYSYSYSYSYSYSYSYXzL" +
            "bdtvOc5u7fcmdSYSYSYSYSYSYSYSYSYXzLbby3nOc5u33JnUmEmEmEmEmEmEmEmEmF8y223285znObfcmdSYSYSYSYSYSYSYSYSY" +
            "XzLbbb3nOc5zl9yZ1JhJhMwAAvmW223vOc5znL3oAEzMzOajMzMzHe973vczGgHfADyAHkkADyQDpoBY2BQcBxVVUcAzMzIzMzMH" +
            "kgHTQCxsCg4DgKD53ve97vtAAAvmW223vOc5znL3oAAF8q223nec5znL30AAC+VbbbzvOc5zl76AABfKttt53nOc5y99AAAvlW22" +
            "87znOc5e+gAAXyrbbed5znOcvfQAAL5VttvO85znOXvoAAF8q223nec5znL30AAC+VbbbzvOc5zl76AABfKttt53nOc5y242BY0A" +
            "6SAeQB5IgAeSAdNALGwKqqqpAPIAzMzMjMzMDyQDpoBY2BQcBwFeyZmZmZmZmZmS+VbbbzvOc5zl76AABfKttt53nOc5y99AAAvl" +
            "vltt5zvOc5y94AABfLfLbbznec5zl7wAAC+W+W23nO85znL3gAAF8t8ttvOd5znOXvAAAL5b5bbec7znOcveAAAfL8t8tt3e7u72" +
            "94AABfLfLbd33d3be8AACZzWZrMzLv13d5mZmOAoNgWNAOkgHkA8kIAHkgHTQFVVVTQDpIB5AMzMzMjMzAeSAdNALGwKd7377QAA" +
            "L5b5bbu+7u7b3gAAF8t8tt3fd3dt7wAAC+W+W27vu7u294AABfLb8tu7vu7tvdAAAvlt+W3d33d23ugAAXy2/Lbu77u7b3QAAL5b" +
            "flt3d93dt7oAAF8tvy27u+7u290AAC+W35bd3fd3be6AABfLb8tu7vu7tttt7+d73v3ve9cBQbAsaAdJAPIDyQQAPJAqqqqNgWNA" +
            "OkgHkBmZmZmRmYB5IB00Asb9kzMzMzMzMzMzOazM3mZd37u7b3QAAL5bflt3d93dt7oAAF8tvy27u+7u290AAC+W35bd3fd3be6A" +
            "ABfLbftu7u+7tvfwAAC+W2/bd3d93be/gAAF8tt+27u77u29/AAAL5bb9t3d33dt7+AAAXy237bu7vu7b38AAAvltv23d3fd223M" +
            "zFjYFBwHAUGwLGgHSQDyB5IEAVVVVDgKDYFjQDpIB5AzMzMzMjMAeSAdNeyZmZmZmZmZmS+W2/bd3d93be/gAAF8tt+27u77u29/" +
            "AAAL5bb9t3d33dt7+AAAXy237bu7vu7b38AAAvltv23d3fd23v4AABfLbb+Xd3d923v0AAC+W238u7u77tvfoAAF8ttv5d3d33be" +
            "/QAAL5bbfy7u7vu29+gAAXy23Ky7u79eZmZmZjpoBY2BQcBwFBsCxoB0kA8g8kqqqqCg4DgKDYFjQDpIB5BmZmZmZkYAeT7JkAAL" +
            "5bbfy7u7vu29+gAAXy22/l3d3fdt79AAAvltt/Lu7u+7b36AABfLbb+Xd3d923v0AAC+W238u7u77tvfoAAF8ttv5d3d33be/QAA" +
            "L5bbbu7u7vtvfgAAF8ttt3d3d323vwAAC+W227u7u77b34AHOc5znOOwFVV0dw8AZ1nMzMzMzuzNALGwKDgOAoNgWNAOkhWuc1wC" +
            "xsCg4DgKDYFjQDpIB5DMttttue0AAC+W227u7u77b34AABfLbbd3d3d9t78AAAvlttu7u7u+29+AAEvlttu1VdHbW9AFVV0dtb0A" +
            "VVXR21vQBVVdHbW9AFVUxzW9AFVUxzW9AFVUwACAB5IB00AsbAoOA4Cg2BY0KrfJ4A6aAWNgUHAcBQbAsaAdJAPIz76MzMzMy7u7" +
            "u8ZMfRgCqqY5regCqqY5regCqqY5regCqqY5regCqqY5regCqqY5regCqqY5regCqqG965wAqqjWZmZgzMjMzMzMeSAdNALGwKDg" +
            "OAoNgWNCq3yeAOmgFjYFBwHAUGwLGgHSQD0gHiAB5IB00AsbAoOA4Cg2BY0A6SAeQgAIftAeTgDpoBY2BQcBwFBsCxoB0kA8jyQB" +
            "AA8kA6aAWNgUHAcBQbAsaAdJAPI6aAIAHkgHTQCxsCg4DgKDYFjQDpIB5FjYCAB5IB00AsbAoOA4Cg2BY0A6SAeRQcAgAeSAdNAL" +
            "GwKDgOAoNgWNAOkgHkcBQIAHkgHTQCxsCg4DgKDYFjQDpIB5GwLCAB5IB00AsbAoOA4Cg2BY0A6SAeRoB0QAPJAOmgc5znCQDyPJ" +
            "AEADyQDpoBY2BQcBwFBsCxoB0kA8jpoAgAeSAdNALGwKDgOAoNgWNAOkgHkWNgIAHkgHTQCxsCg4DgKDYFjQDpIB5FBwCAB5IB00" +
            "AsbAoOA4Cg2BY0A6SAeRwFAgAeSAdNALGwKDgOAoNgWNAOkgHkbAsIAHkgHTQCxsCg4DgKDYFjQDpIB5GgHRAA8kA6aAWNgUHAcB" +
            "QbAsaAdJAPIkA8QAPJAOmgFjYFBwHAUGwLGgHR3ve973vvZ/3kkyZkn9+STJmSfzySZMyRkkyZkn78kmTMk/nmSTJmSfrkkyZknz" +
            "JJkzJP6ZJMmZJ/XMkmTMk/XJJkzJPckmTMk+5JMmZJ/5kkyZkjJJkzJP55JMmZJ9ySZMyT9skmTMk/uySZMyT+mSTJmSfmSTJmSf" +
            "8ZJMmZJ+mSTJmSf1ySZMyT5kkyZkn8skmTMk/+ySZMyT9ckmTMk+ZkkyZkn7ZJMmZJ+2STJmSfuyZMzJMmf2ySZMyT+2STJmSf/m" +
            "KCskyms2f4HgoAllX//6/29v+a/v/9DriB/////+9DTv9+5G8fvg17/z+vcnv9wBvfHgJEACAAAAA+EgIAAABgDgYkA000AGg0AA" +
            "B6hoaBo0BiGg09QGgAAAaaNNA0ANADRoND0amTRoaep6jTPVEAA0AyZBoNMmIZADEAZDTRgIGgaBoAAYgyaaMmjTQyGTIYQGJoMT" +
            "EDCAAaAZMg0GmTEMgBiAMhpowEDQNA0AAMQZNNGTRpoZDJkMIDE0GJiBgaU9TKn6n/6qlVGjQ0GQDQDQA0yAANAAAABoyMhoyAGg" +
            "AA0AAAaAAAAKP//1VVT/2qqfqn/vVSnqQZAyaZMjTQNAAZMmhpoNBpoGRoAxANDAgZA0AaMgNGjQGgA0GQAqKoqm2e9UqRpoMTIy" +
            "ZGmQYjRoBiNNB6jTBPUDA1M1GDSbUDTEwnqDJ6TRieoYRhNNDIANDTJHSkDsqRm9NDAXXSlUfF9CgYQQYQQQYQRfU8qs6cA0Ndtm" +
            "Lis1wBDC/b5N35/edFwd34PNfv5T83WIghvUQQ7REEN8iCHaIgh6REEOzRBCogh2aIIdKiCHp/Q4Hd97+HgeNw++3nIey5pHtuo6" +
            "nXu/pdV1e8+LptKmxuA1KmxuA1KmxuA1KmxuA1KmxuA1KmxuA1KmxuA1KmxuA1KmxuAznOc5AAAAAAAAAAAAAAAAAANSpsbgNSps" +
            "bgNSpsbgNSpsbgNSpsbgNSpsbgNSpsbjTTTTaRdNNemmmmmmm1OlWotRai1FqLUXVma8zMzNMRt1FqLUWotRai7SpttKm20qbXxx" +
            "vxxxxxwznOc5AAAAAAAAAAAAAAAAAANcSpttItRai1FqLUWotRai6szXmZmZpiNuotRai1FqLUWotRai6szXmZmZptYi1FUi1FqL" +
            "UWotRai6szMzMzbxGVFqLUWotRai1FqLUXVma8zMzNMRt1FqLUWotRai1FqLUXVma8zMzNMRt1FqLUWotRai1FqLUXVma8zMzNMR" +
            "t1FqLUWotRai1FqLUXVma8zMzNMRt1FqLUWotRai1FqLUXVma8zMzNPYbEaVFqLUWotRai1FqLUXXs2a9mzZs2bNMRt1FqLUWotR" +
            "ai1FqLUXVma8zMzGc5znIAAAABy5cuXLly5cgAAAAAAAAAADbUqWbgNSpsbgNSpsbgNSpsbgNSpsbgNSpsbgNSpsbgNSpsbgNSpd" +
            "mAGpUuzADOc5zkAAAAAAAAAAAAAAAAAA/hylTffjjHHHHHBqVLswA1Kl2YAalS7MANSpdmAGpUuzADUqXZgBqVLswA1Kl2YAalS7" +
            "MAM5znOQAAAAAAAAAAAAAAAAADUqXZgBqVLswA1Kl2YAalS7MANSpdmAGpUuzADUqXZgBqVLswA1Kl2YAalS7MAM5znOQAAAAAAA" +
            "AAAAAAAAAAD/vKVN9+OMcccccGpUuzADUqXZgBqVLswA1Kl2YAalS7MANSpdmAGpUuzADUqXZgBqVLswAznOc5AAAAAAAAAAAAAA" +
            "AAAAP18pU3344xxxxxwalS7MANSpdmAGpUuzADUqXZgBqVLswA1Kl2YAalS7MANSpdmAGpUuzADOc5zkAAAAAAAAAAAAAAAAAA1V" +
            "S7MANSpdmAGpUuzADvfKSNttsVhqsOHDhwyXuAABa0qpJJJe4AAFrSqkkkl7gAAWtKqSSSXuAABa0qpJJJe4AAFrSqkkkl7gAAWt" +
            "KqSQc3Nzc3NzcwAAAAAAAAAAAAAAEkkkkkkkkkns/D/OMxgAAGDBiqsWLFixSXuAABa0qpJJJe4AAFrSqkkkl7gAAWtKqSSSXuAA" +
            "Ba0qpJJJe4AAFrSqkkkl7gAAWtKqSSSXuAABa0qpJJJe4AAFrSqkkkl7gABvjfrJapJJJgwYMGDBzAAAAAAAAAAAAAAAAAAG2wAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAebAHAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAfD7x57+" +
            "PgOd9v2X5vUdX6byHSeT7DpOx8d2PL0n6vI+o/92/wO94rwt/z/kfZ6nJvNwPxIghTpP2cwiCHbcBEEOd1oghuUQQ4BEEOt79EEO" +
            "J3W4RBDvkQQ+mRBDnvN6z1PgIgh6pEEPTe6+1sRBDpPl/jRBDWiCHu8hBD52xEEP97ndoghxaIIfp/KiCGIgh9BEEO/RBDwEQQ+5" +
            "03CIgh9HUiCG6RBDwUQQ6j+24IghwUQQ4tEEOm5BEEOypEEO99H9CIIbPQ9wiCHb/63/b/Y7Xse+9H/nh7zNWw6khHux4/tR+LVh" +
            "ZYWGF87hEVOMhspVIr5VG1SzBvsaLRaJWTz+HQf0cZI5CyTJYzNkX6UoE8J/Zh81kZJjo1bmhezw5DIFBIaBkZqDDEiUT8xuCELQ" +
            "gYvGoGs5lkPigQoVJASAS8OXo5OICjbZNySgMtFDZPpndhCDWbGjxgP1ADcHx6VN/i7kinChIZuVK74=" +
            ""
    )

    /** "hello " and "world" as two bzip2 streams, one after the other. */
    val TWO_STREAMS: ByteArray = Base64.getDecoder().decode("QlpoOTFBWSZTWXZp4NQAAAERAEAAAkSgADDNAMNGKZcXckU4UJB2aeDUQlpoOTFBWSZTWVnOe8sAAAIBgAQEkIAgADDNAMGkwHF3JFOFCQWc57yw")

    /**
     * A .tar.bz2 with model-x/README.md, model-x/a.onnx ([lcg] 3000 bytes, seed 777),
     * model-x/test_wavs/0.wav and model-x/tokens.txt ("x 0\ny 1\n").
     */
    val MODEL_TAR_BZ2: ByteArray = Base64.getDecoder().decode(
            "QlpoOTFBWSZTWXJPL4IAAzB/////////////////////////////////////////////4AhfGfXvfe75r3Hl3S7t9Prnvb3bu9Wr" +
            "s3t933V98ZVPCZT00w9RppPUmzSJ6MmTMptU2R6p6MKbRoaMNJowRgU/SZNkTTJpgE2p6m1GmgHpPUyYj0TRHjSME9JtR6QY0jT0" +
            "09UYpvDVGZE2p5Keyo9NpHog6n6kGTaeqMRjRNNNMnpNA2pptDUGajagyaeptGJqPUZqNNGjR5CZNNqaNANDNRp6j0jNCHoam0ZR" +
            "oY0npGaQ9qZNNpQMQ2oz1RtJpoAyG1NNMh1NGTAjNA0aA0mTZNGpg0nimmmBNGmE2k0MmCGmm0mahphoZNRk2piabTRkanppPQEN" +
            "oCYQxNMNTRhMATJiGg2powj00aENAyoZAxN6hGJoHoE9A1DINDIGmBlPUbSeNRP1R5QHqY8kygb1EPTSDajTEMaIeQ0TDUaYR6Qa" +
            "eiHqA0NP1BMDUeU0ANGmhkepkZpqGVNHppkj1NPKNpA2jSeU2mp6E9J6nlMwU0wj0nplNDQAPU09TTT1NBmowmh6jTQ0GaeqZHqP" +
            "RDJgaGUPUemo9TRtQDTQNHqPSPKZA9E002p6nqabSPSAapIxT02k1Nqep+qPQgPSZAZNMTajA1NPUHqMnpNMQ00GCGEYgaPRGjRp" +
            "o0empiYgaGJ6g0DRptT0mjTQ0B+pNANGhp6ho0Bpk0ZNDTJ/ZDVx2jUuIANkRD0wAghCdIBAASVSlzdwl1gGOAKAB8yYYWUBgAJF" +
            "EYIIrIlOFUOaABB6DsT9imcJWRPUvw/fUVOq+Wbn5o5uol1t/ABTe+pzMVGl2qDQTZqhRVbTJzjZI0D2gqK70W12d/y089iF1ZWt" +
            "ym6RsDNx1Dl7dUi85Wzgb1tTzsYZo2Jh5R3ZwhieSrv32Zfnkg1HF9NVKTVSijlsl1HrUclmVUzSS/dbATsWVUt22su9IPItP4yt" +
            "U2fQ6PYHk2nixjxDpSVeswX+yb3IIskNMGgWbTrUwBuhye8ItfAOsmKNtYQp85u5HnqBC2reQlmVHkgr0WH2M3Oe1+SSbV9akEv3" +
            "pkgPhLWCDvvtq9n7CxSYMczl43Ob5TXAHXVNH8yDwhINaYaAYatn1EfcH5v7TLrvFV4AxwBbRHzFXXXgYcGjnGAWayqoJADKq2cL" +
            "f6jldnVKbKQykXphz3laggZyISplsKtSd3niVyCiFg+UVgJeUI37sx47hgvSUXIRf5+o5mLxsTG8zftf7TkkQsrvZZK0TJpkXxdy" +
            "Zw2xCNVrZM1ImgQAODq5gMX+GWIk3NNhVFitEr21P4r3TnCInaQQipBoGU7cL7tzeu82oqjtV4tD179HcnS9J3H2g+GLuVZqN0tu" +
            "Q2v9Nopje2PAKJ381cFE0eBjQ9ZFCLtZ0ccz6y6Mg0GUx4zzsPgEvzNs6r3ggNBrZ9346I9L1oM7mp5THuQACAJkCWmZmLqdb1l9" +
            "7r7bM02ezyqa5Uad8FWwi+L06MyIJpUTlf1YUsBEAr0zAAQHUyzPy6PANgAgIqRZkTQAGNMAHg/rpmNo4JjQdq0MMIB3dM+qt1kN" +
            "hbC8sVgC3cNV0TbEFWBa4h8U5yd0U/mgThkABlEQJwSAAOOuwzZampeVpt3DIMOqm76+k3mIpzt7WyjsBFhnj3+6PdtrcaZFQZVI" +
            "TJXSvjEwHcr0mP+tur38LZ3M9iZ3s1i1/JTYdqfl3zjV3L3fPBNsmzrCbE0AVejkmxX2oDGyc0XvGeG99tKwx43dAhYdEk1IuMGy" +
            "/DzXzcYONkcCNrr7uXMJSz7XRicT7hKN8kgSyjZUmvr73f3F8bNGiAYKqts7tPoeIws55sjactzyEyhOEGtc7dJJIXdTbpsQJv6k" +
            "81UmHyVs0kA07SVCeF+BoK9phlpipJsErvDAVkaJD04Y/ZmbcBh2e5LIlCNNqLpd4cQzCO6QI3NrKNmWqHFaHzyj7IgxoYnb2YSn" +
            "RV7zzgX0c/oXyDKYFd7Cm4SJKAddEHSADK0sJJO+X36od1WDl4shnoyMlo2UujlEJs8m+oiqBHVoZUo2NmBe7/Kp7SxW34LJw1ev" +
            "yVncuJpxtlSwwhjQhu9Ca2V2JVNd6HSBzfXlmuE2WkWzW1SyJrfOWGsHZqSKj5+Js5llvId8cgj+X+DFCvKqaWlnVk9YHaPoxBUw" +
            "vMmomzKeVnEgIR9nIZt+Khu2TmhtDiZQTTLnpeUlS7Z4a2Vf3H6a0zEIBK5qmjbY8fSz0MYzn4X85uBSx0+mZRhAC4X9qE4Dg5iO" +
            "sUefBTvNf51ZBHPV/J+oqYcCZzCguVRy2ke0mIDMBqQ2TqNlXNFqWHiyWEyn0nmjzwNUnrouGqdLMNU+m3blcnnRqYpuTrTT4SBw" +
            "aQ1t+KXCWXtPqYqiJZCkCPFv4Fg4a6tp29myhnlnrVNMbuVxmzqqq23PSTfjeVl/k+XTOXBnD8K1DVqL0DqnhPvoo7pDQsNsMMKO" +
            "jt9HaXB6Cyj3jUdK7c8gf3ZZEHFgAWJU2ihPICXZ4+O40OvJl21alrAWi3dqrN/sezjotWyY3YDhHKzdKXACTs25KEEShQADbrWf" +
            "Xf1YrIuLqzsh0i+ZyLcmjaCmVoZe9D/tAWrVCDJZ/9V8GkAA1nqcPkaGUG2JYjUUfSIozXkf3jGTLvg3t2AAaPpHbmFfHa0cZMrK" +
            "8hiKxhGoAJLUZHPy0QFbzMp4L3m2wBld5Tpp/Mn5cUKwXQ7XPE3ZEl0a/cNfNO4eLUH39CXRo1cINjP40TG6pmuEc4PSlgACehLV" +
            "Vtm0SOyoXD1vFjpmPBm6zkPt/Z+FI1MXtna3rmU8O8dXPHhqradw6wedb16GXOXYGuN90hNfEHf/iWbSLhTEdgtE9TwnRgBowQnk" +
            "rtWFYIEMNQiRs/pL9jDCaXWhnWMxjeBwKY8TLqAJoYpmScwswZ73VmwnIvD7kZpXDOrmFPfPZlXGUBcFljeQJrxwhD0MZ1+2KJip" +
            "9bcrnk2blUvMLS9bzGMGNXilFBDlfwFhNiJXUq4I86oLoyZAxXkO1WWeL9qwGML1+buZeNrjDP2TQLDs4MjGiS9HBxHo8lXp1SMc" +
            "9VRAa2iIg6Eva3Q2aEExcZdLxsLPt7rSqZgu0ONf6RGOp5BLhLH9yuraOYGW1EyGWciJDnH8G/7rUbXKXlMmkE9XystUi5o9FU6V" +
            "XYOkTWkXNe74EkUiFEEvEml70MuKc96KBDdSPwYs+K9opAw7rOg+V1Dhq4wGXDs0SWABwqcmpxvPGJhzM+Z8BZUJ96cE9dvMXfYG" +
            "bqKtrNBZYl1r+24UGIp7cg9vFE3TeG5Qxi0kOg+VqCRPSgJljQZGVdHg0X21NWI0p6pJHaNQVg2D98Y9woIyovQlIK8Mw/6rSTTf" +
            "pOh3yVIwNMat6rhRopBOVFza+YLfHXVD2P6XF9AR9IIjMFuA1qhWhwKrA35R78NaTdbE4mL8SDdloLtM7HikSmTOWQrVUpHq78HY" +
            "1JkDVJqVKAjXvnLqrKo+MKaUPok8oYC9bo8ypJi+2/3bI+s46RY3uk920+tvwVD+Na6ldaytMJwIa5Cn9wTWm3JqN+G3dz4cxBpb" +
            "JnaCrQiuVAi65Dpst06h1890z+p8smeKoCKkhQKS2La/5tIceOvP5a5lfCK9L4jR2+q9DvHHf/KeaNYRjX9lv4C36QTRsfNxNUEH" +
            "A5dP43Ea1pKTAvDd9aM/6ENwAy1ymkar5czHGat8aXteuNRZ8pE3Ul24IOeOfRQi4NunCofZDU/UIJUEsrbkAvml7CbgMSj5yew6" +
            "EjXE8XLew6rWMosKF8VRdRB7o3hx527TM4QjQwLktacneYko+pgsKDeA+zQFwLqhoj1bnhQkIHwiKvxd0Qay1Uvw/WTKOGvuWCsu" +
            "5sxNMOewiNCwKelC6JFlS9HIhkppq/cfTrTFiHIWiHwJO11xJXUV+qevc6kV3IpouUZ5lOS5VnFqXkozXaeEEH3mZyCO8Q3Ic90Z" +
            "DazgQ5KQmKR+cy2snGVGHo3wD9cW+QkkoWWtviN0KNtpeVPKIRCWGM+vT440qifZqUrxSO/Wv8vUlzUiQIOAsWKlNPY2ccx+x8X6" +
            "tMabB4dktQPKnMbLWZqdgckPfZ3LceYJ8oXbo0ysLIGmWDp4cbWpb0kvIxVQasjYyE4+S+cRRJx8FtFTm3ah+zisBXFG5p7dDyb0" +
            "tDPKLYyyuNQoDqEK7bKJAescqRuaQzLn2ZcIVfw6TiXQF8vKLmkaknBguvCKbCxkatwsTAjtlS39WRKtVBBzHOHi4VFZqYmKTqKw" +
            "SKR2T2PSwJTiXynPjSJoKvS1rX18zrjrprKAPYSjMomEqwgAxg3dDkM6Y2MkudeX1BYl8hPB4yZZK4msoeE6d4jB5vwIfNyDbcs7" +
            "bumb2N6muorVqex21Dvo9JtwZRbVYQPNBvHM2rJMe+zdIyXmuS7IbuZyyToIYlsfDBxtVQeGSqTjHbSTl4Sz6qQQ5OiKgVrvSxi/" +
            "pw46in7s4DBgUuuJUqzF/iow+NSszkZO0gZrTB3APthw8pdS1RhoMRoLNbc7ZqFClOts3r3StU7aiWLScBEDeXzDc56wjpxKLaZv" +
            "OrZTqpli+RMPu5Ac/6zrmjKL+WxChPJKZTwK8+Q8Lm9Jc/9c4jvlA+cpVRl7nl6ISXztfysPRp13V45uiXQNq9aIgjjsB2BMd8n5" +
            "Gbu/yFwUcGgkhqgZlvNIuHSsisK21YZZHUca5VeKbe4y9FFzD2cdWDkuSncO4kyotXnZ8Sw25UJULz5qRYMTb3gNnrZePFAwdqxr" +
            "HVt50DAWSIdJfXgLAQPyAAXM+BYUs79aCAh56FRC38TCbt/+Qef1xR8laUaDiGKaRH7pPjtQDGHECwOAAUkKW5bcbDGUDuUee/4u" +
            "5IpwoSDknl8E" +
            ""
    )
    const val MODEL_TAR_BZ2_SHA256 = "15a78956ce21cbdc6e0e8d660474a3077fed6c1c88c0417d428db60b4f90e4ea"
    const val A_ONNX_SHA256 = "0194ec64810fb35e28b0bceaf74c68330619f07a712ddfbd9ecbeb9d1e3b6582"
    const val TOKENS_SHA256 = "461f4bfb90ed4d79ba3315e4c6289e428db91d678b017f4d11f4861f5bd63f54"

    /** The bytes of a simple generator, the same as the one the fixtures were made with. */
    fun lcg(n: Int, seed: Long = 12345): ByteArray {
        var x = seed
        return ByteArray(n) {
            x = (x * 1103515245L + 12345L) and 0x7fffffffL
            ((x shr 16) and 0xff).toByte()
        }
    }

    /** What [PAYLOAD_BZ2] holds: 3000 lines of text, 1000 times 'a' (long runs), and 300 random bytes. */
    fun payload(): ByteArray {
        val text = StringBuilder()
        for (i in 0 until 3000) text.append("line ").append(i).append(": the quick brown fox jumps over the lazy dog\n")
        return text.toString().toByteArray(Charsets.US_ASCII) + ByteArray(1000) { 'a'.code.toByte() } + lcg(300)
    }

    /** A test model shaped like a recogniser download, pinned to [MODEL_TAR_BZ2]. */
    val MODEL = EarsModels.Model(
        id = "model-x",
        part = EarsModels.Part.RECOGNIZER,
        url = "https://example.invalid/model-x.tar.bz2",
        size = MODEL_TAR_BZ2.size.toLong(),
        sha256 = MODEL_TAR_BZ2_SHA256,
        archiveDir = "model-x",
        files = listOf(
            EarsModels.Kept("a.onnx", 3000, A_ONNX_SHA256),
            EarsModels.Kept("tokens.txt", 8, TOKENS_SHA256),
        ),
        licence = "test",
    )
}
