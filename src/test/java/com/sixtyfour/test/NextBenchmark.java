package com.sixtyfour.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.sixtyfour.Assembler;
import com.sixtyfour.Basic;
import com.sixtyfour.cbmnative.NativeCompiler;
import com.sixtyfour.cbmnative.mos6502.c64.Platform64;
import com.sixtyfour.config.CompilerConfig;
import com.sixtyfour.config.MemoryConfig;
import com.sixtyfour.test.helper.JsrProfiler;
import com.sixtyfour.test.helper.ProfilerData;

public class NextBenchmark {

	private static final int ITERATIONS = 2048;
	private static final int CHECKSUM_OK = 49152;

	public static void main(String[] args) {
		benchmark("named, positive step", "0", "1023.5", ".5", "NEXT I", "1024");
		benchmark("bare, negative step", "1023.5", "0", "-.5", "NEXT", "-.5");
		verify("limit pointer crosses page", new String[] {
				"10 S=0: FOR I=1 TO 3",
				"20 S=S+I: NEXT I",
				"30 IF S=6 AND I=4 THEN POKE " + CHECKSUM_OK + ",1",
				"40 END"
		}, 3, 0xfa);
		verify("both pointers cross page", new String[] {
				"10 S=0: FOR I=3 TO 1 STEP -1",
				"20 S=S+I: NEXT",
				"30 IF S=6 AND I=0 THEN POKE " + CHECKSUM_OK + ",1",
				"40 END"
		}, 3, 0xfc);
		verify("zero step at limit", new String[] {
				"10 S=0: FOR I=5 TO 5 STEP 0",
				"20 S=S+I: NEXT I",
				"30 IF S=5 AND I=5 THEN POKE " + CHECKSUM_OK + ",1",
				"40 END"
		}, 1, -1);
		verify("named NEXT skips inner FOR", new String[] {
				"10 S=0: FOR I=1 TO 3",
				"20 FOR J=1 TO 2",
				"30 S=S+I: NEXT I",
				"40 IF S=6 AND I=4 THEN POKE " + CHECKSUM_OK + ",1",
				"50 END"
		}, 3, -1);
		verify("loop variable changed in body", new String[] {
				"10 S=0: FOR I=1 TO 10 STEP 2",
				"20 IF I=3 THEN I=8",
				"30 S=S+I: NEXT I",
				"40 IF S=19 AND I=12 THEN POKE " + CHECKSUM_OK + ",1",
				"50 END"
		}, 3, -1);
	}

	private static void verify(String name, String[] source, int expectedCalls, int frameLowByte) {
		CompilerConfig config = new CompilerConfig();
		config.setLoopOptimizations(false);
		config.setIntOptimizations(false);
		config.setOptimizedLinker(true);
		config.setThreads(1);
		List<String> code = new ArrayList<>(NativeCompiler.getCompiler().compile(config, new Basic(source),
				new MemoryConfig(), new Platform64()));
		if (frameLowByte >= 0) {
			Assembler unpadded = new Assembler(code);
			unpadded.compile(config);
			int stack = unpadded.getProgram().getLabelsContainer().get("FORSTACK");
			int padding = (frameLowByte - stack) & 0xff;
			int stackLine = -1;
			for (int i = 0; i < code.size(); i++) {
				if (code.get(i).startsWith("FORSTACK .ARRAY")) {
					stackLine = i;
					break;
				}
			}
			if (stackLine < 0) {
				throw new AssertionError(name + ": FORSTACK declaration not found");
			}
			if (padding != 0) {
				code.add(stackLine, "NEXT_TEST_PAD .ARRAY " + padding);
			}
		}
		Assembler assembler = new Assembler(code);
		assembler.compile(config);
		if (frameLowByte >= 0 && (assembler.getProgram().getLabelsContainer().get("FORSTACK") & 0xff) != frameLowByte) {
			throw new AssertionError(name + ": FORSTACK is not at the intended page offset");
		}
		assembler.getMachine().addRoms();
		JsrProfiler profiler = new JsrProfiler(assembler);
		assembler.getCpu().setCpuTracer(profiler);
		assembler.run(config);
		if (assembler.getMachine().getRam()[CHECKSUM_OK] != 1) {
			throw new AssertionError(name + ": loop result or exit value did not match");
		}
		ProfilerData nextCall = profiler.getCollectedData().stream()
				.filter(call -> call.getCommand().equals("JSR NEXT"))
				.findFirst().orElseThrow(() -> new AssertionError(name + ": JSR NEXT was optimized away"));
		if (nextCall.getCalls() != expectedCalls) {
			throw new AssertionError(name + ": expected " + expectedCalls + " NEXT calls, measured " + nextCall);
		}
		System.out.println(name + ": " + nextCall.getCalls() + " NEXT calls, result verified");
	}

	private static void benchmark(String name, String start, String limit, String step, String next, String exitValue) {
		CompilerConfig config = new CompilerConfig();
		config.setLoopOptimizations(false);
		config.setIntOptimizations(false);
		config.setOptimizedLinker(true);
		config.setThreads(1);
		String[] source = {
				"10 S=0: FOR I=" + start + " TO " + limit + " STEP " + step,
				"20 S=S+I",
				"30 " + next,
				"40 IF S=1048064 AND I=" + exitValue + " THEN POKE " + CHECKSUM_OK + ",1",
				"50 END"
		};
		List<String> code = NativeCompiler.getCompiler().compile(config, new Basic(source), new MemoryConfig(),
				new Platform64());
		Assembler assembler = new Assembler(code);
		assembler.compile(config);
		assembler.getMachine().addRoms();
		JsrProfiler profiler = new JsrProfiler(assembler);
		assembler.getCpu().setCpuTracer(profiler);
		assembler.run(config);

		if (assembler.getMachine().getRam()[CHECKSUM_OK] != 1) {
			throw new AssertionError(name + ": loop result or exit value did not match");
		}
		ProfilerData nextCall = profiler.getCollectedData().stream()
				.filter(call -> call.getCommand().equals("JSR NEXT"))
				.findFirst().orElseThrow(() -> new AssertionError(name + ": JSR NEXT was optimized away"));
		if (nextCall.getCalls() != ITERATIONS || nextCall.getTicks() <= 0) {
			throw new AssertionError(name + ": expected " + ITERATIONS + " NEXT calls, measured " + nextCall);
		}
		System.out.printf(Locale.ROOT, "%s: %,d NEXT calls, %,d cycles, %.2f cycles/call (excluding caller JSR)%n",
				name, nextCall.getCalls(), nextCall.getTicks(), (double) nextCall.getTicks() / nextCall.getCalls());
	}
}
