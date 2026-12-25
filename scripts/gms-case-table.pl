#!/usr/bin/perl
# Makes OpenGMK/minipc/src/windows/case_table.rs from the real runner's log of the reference test
# (OpenGMK/gmsref/expected/reftest.txt): the lines "<group> upper <c>:<code>" and "<group> lower <c>:<code>" give what
# string_upper and string_lower turn each character into, for the ones they change. Characters below 256 aren't put in
# the table (strings.rs has their rule), and each direction is kept as runs: from `start` to `end` every `stride`
# characters, each turned into itself plus `delta`.
#   perl scripts/gms-case-table.pl OpenGMK/gmsref/expected/reftest.txt > OpenGMK/minipc/src/windows/case_table.rs
use strict;
use warnings;

my %map = (upper => {}, lower => {});
while (my $line = <>) {
    $line =~ s/\r?\n$//;
    next unless $line =~ /^\S+ (upper|lower)((?: \d+:\d+)+)$/;
    my $way = $1;
    for my $pair (split ' ', $2) {
        my ($from, $to) = split /:/, $pair;
        next if $from < 256;
        die "$way $from: $map{$way}{$from} and $to\n" if exists $map{$way}{$from} && $map{$way}{$from} != $to;
        $map{$way}{$from} = $to;
    }
}

sub runs {
    my ($m) = @_;
    my @from = sort { $a <=> $b } keys %$m;
    my @runs;
    while (@from) {
        my $start = shift @from;
        my $delta = $m->{$start} - $start;
        my ($end, $stride) = ($start, 0);
        while (@from) {
            my $next = $from[0];
            my $step = $next - $end;
            last if $m->{$next} - $next != $delta || ($stride && $step != $stride) || $step > 2;
            $stride = $step;
            $end = shift @from;
        }
        push @runs, [$start, $end, $stride || 1, $delta];
    }
    return @runs;
}

print "// Made by IWannaOpen's scripts/gms-case-table.pl from the real runner's log (gmsref/expected/reftest.txt): don't edit.\n";
print "// (start, end, stride, delta): every `stride`th character from `start` to `end` becomes itself plus `delta`.\n\n";
for my $way ('upper', 'lower') {
    my @runs = runs($map{$way});
    printf "pub const %s: [(u16, u16, u16, i32); %d] = [\n", uc($way), scalar @runs;
    my $line = '   ';
    for my $run (@runs) {
        my $item = sprintf ' (%d, %d, %d, %d),', @$run;
        if (length($line) + length($item) > 120) {
            print "$line\n";
            $line = '   ';
        }
        $line .= $item;
    }
    print "$line\n" if $line ne '   ';
    print "];\n";
    print "\n" if $way eq 'upper';
}
