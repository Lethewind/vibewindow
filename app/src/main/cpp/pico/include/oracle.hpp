#pragma once
#include "kernel.hpp"
#include <complex>

namespace oracle {
// Full convolution n+m-1 doubles. Delay: n output samples of sum x[k]*sinc(i-delay-k),
// windowed with >=48 samples/side; outside input is zero. No runtime DSP dependency.
void direct(const double* x, int n, const double* h, int m, double* y);
void sinc(const double* x, int n, double delay, double* y);
// Full-phase design target (not fitted table), including common Center delay,
// +half Woodworth on left for rightward incidence, opposite on right.
std::complex<double> target(PaVec unit, int ear, double hz);
// Independent ellipsoid, asymmetric pinna. delay in samples (L minus R).
double ellipsoid_itd(PaVec unit);
std::complex<double> reference(PaVec unit, int ear, double hz);
// Metres in positive-axis shoebox, source and listener strictly inside, unity
// source. n mono RIR samples including direct and reflected propagation.
void room(PaVec dimensions, PaVec source, PaVec listener, double* h, int n);
}
