CXX ?= g++
CXXFLAGS ?= -std=c++17 -O2 -Wall -Wextra -Werror
FW := ../ojos
GFX ?= /home/claude/nrf/libraries/Adafruit-GFX-Library/src

all: ojos_sim eyes_preview eyes_golden reunion_test gift_test shake_test integrity_test transition_test presenter_test player_test save_test textwrap_test motion_test dizzy_test

ojos_sim: sim_main.cpp MemItemStore.h $(FW)/Protocol.cpp $(FW)/CommandHandler.cpp $(FW)/*.h
	$(CXX) $(CXXFLAGS) -I$(FW) -I. sim_main.cpp $(FW)/Protocol.cpp $(FW)/CommandHandler.cpp -o $@

# Eye preview on the PC (uses Adafruit GFX and fake Arduino headers in shim/)
eyes_preview: eyes_preview.cpp $(FW)/eyes.cpp $(FW)/eyes.h
	$(CXX) -std=c++17 -O2 -DARDUINO=100 -Ishim -I$(GFX) eyes_preview.cpp $(FW)/eyes.cpp $(GFX)/Adafruit_GFX.cpp -o $@

eyes_golden: eyes_golden.cpp $(FW)/eyes.cpp $(FW)/eyes.h
	$(CXX) -std=c++17 -O2 -DARDUINO=100 -Ishim -I$(GFX) eyes_golden.cpp $(FW)/eyes.cpp $(GFX)/Adafruit_GFX.cpp -o $@

reunion_test: reunion_test.cpp $(FW)/reunion.h
	$(CXX) $(CXXFLAGS) reunion_test.cpp -o $@

gift_test: gift_test.cpp $(FW)/gift.cpp $(FW)/gift.h
	$(CXX) -std=c++17 -O2 -Wall -DARDUINO=100 -Ishim -I$(GFX) gift_test.cpp $(FW)/gift.cpp $(GFX)/Adafruit_GFX.cpp -o $@

shake_test: shake_test.cpp $(FW)/shake.h
	$(CXX) -std=c++17 -O2 shake_test.cpp -o $@

integrity_test: integrity_test.cpp MemItemStore.h $(FW)/Protocol.cpp $(FW)/CommandHandler.cpp $(FW)/*.h
	$(CXX) $(CXXFLAGS) -I$(FW) -I. integrity_test.cpp $(FW)/Protocol.cpp $(FW)/CommandHandler.cpp -o $@

transition_test: transition_test.cpp $(FW)/transition.cpp $(FW)/transition.h
	$(CXX) $(CXXFLAGS) -I$(FW) transition_test.cpp $(FW)/transition.cpp -o $@

player_test: player_test.cpp MemItemStore.h shim/Adafruit_SSD1306.h $(FW)/Player.cpp $(FW)/Player.h
	$(CXX) -std=c++17 -O2 -Wall -DARDUINO=100 -Ishim -I$(GFX) -I$(FW) -I. player_test.cpp $(FW)/Player.cpp $(GFX)/Adafruit_GFX.cpp -o $@

dizzy_test: dizzy_test.cpp $(FW)/eyes.cpp $(FW)/eyes.h
	$(CXX) -std=c++17 -O2 -Wall -DARDUINO=100 -Ishim -I$(GFX) dizzy_test.cpp $(FW)/eyes.cpp $(GFX)/Adafruit_GFX.cpp -o $@

motion_test: motion_test.cpp $(FW)/motion.h
	$(CXX) $(CXXFLAGS) -I$(FW) motion_test.cpp -o $@

textwrap_test: textwrap_test.cpp $(FW)/textwrap.h
	$(CXX) $(CXXFLAGS) -I$(FW) textwrap_test.cpp -o $@

save_test: save_test.cpp $(FW)/save_scheduler.h
	$(CXX) $(CXXFLAGS) -I$(FW) save_test.cpp -o $@

presenter_test: presenter_test.cpp $(FW)/presenter.cpp $(FW)/presenter.h $(FW)/transition.cpp $(FW)/transition.h
	$(CXX) $(CXXFLAGS) -I$(FW) presenter_test.cpp $(FW)/presenter.cpp $(FW)/transition.cpp -o $@

# Firmware tests on the PC
test: reunion_test gift_test integrity_test transition_test presenter_test player_test save_test textwrap_test motion_test dizzy_test ojos_sim
	./reunion_test && ./gift_test && ./integrity_test && ./transition_test && ./presenter_test && ./player_test && ./save_test && ./textwrap_test && ./motion_test && ./dizzy_test

clean:
	rm -f ojos_sim eyes_preview eyes_golden reunion_test gift_test shake_test integrity_test transition_test presenter_test player_test save_test textwrap_test motion_test dizzy_test

.PHONY: all clean test
