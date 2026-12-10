// Zeitbuzzer – Gehäuse (OpenSCAD)
//
// Ein runder Tischbuzzer: Oben sitzt ein Drehknopf (auf der Achse des Drehgebers), rundherum
// leuchtet ein Lichtring in der Projektfarbe. Vorne (abgeflacht) sitzt ein 0,96"-OLED.
//
// Teile:
//   teil = "boden"      – Bodenplatte mit Turm für den Drehgeber (wird von unten eingesetzt),
//                          Halter für den ESP32,
//                          Stützen für den LED-Ring (Schwarz, liegt schon richtig herum)
//   teil = "gehaeuse"   – Wand mit oberem Rand (Schwarz, liegt fürs Drucken schon richtig herum)
//   teil = "lichtring"  – Streuring über den LEDs (Weiß/Natur, PETG streut schön)
//   teil = "knopf"      – Drehknopf (Schwarz oder Farbe nach Wahl, liegt schon richtig herum)
//   teil = "alles"      – Vorschau zusammengebaut, teil = "schnitt" – halbiert
//
// Druck: 0,2 mm Schicht, 3 Wände, ohne Stützen. Gehäuse und Boden müssen lichtdicht sein.

teil = "alles";

// ---------------------------------------------------------------- Bauteile (nachmessen!)
ring_aussen = 66;    // LED-Ring 24x WS2812B: Außendurchmesser (Adafruit-Maß)
ring_innen  = 52.5;  // Innendurchmesser
ring_dicke  = 1.6;   // Platine
led_hoehe   = 1.6;   // WS2812B 5050
achslaenge  = 20;    // Achse des EC11 ab Auflagefläche (15 oder 20 mm, D-Form)
achse_d     = 6;     // Achsdurchmesser
achse_flach = 4.5;   // Maß über die Abflachung
gewinde_d   = 7;     // Gewindehals M7 des EC11
hals_hoehe  = 7;     // so weit ragt der Gewindehals über die Auflagefläche
esp_l = 22.6;        // ESP32-C3 SuperMini
esp_b = 18;
oled_b = 27.6;       // OLED-Modul 0,96" (SSD1306, 128x64): Platine Breite
oled_h = 28;         //   Höhe (Stiftleiste oben)
oled_dicke = 4;      //   Glas + Platine + Bauteile hinten
fenster_b = 25;      // Sichtfenster (größer als die aktive Fläche 21,7 x 10,9)
fenster_h = 16;
fenster_versatz = 0; // Fenster höher (+) oder tiefer (−) als die Mitte des Moduls

// ---------------------------------------------------------------- Maße
w      = 2.4;        // Wandstärke
t      = 2.4;        // oberer Rand
bd     = 2.4;        // Boden
H      = 32;         // Höhe des Gehäuses über dem Boden
spiel  = 0.25;
schraube = 2.5;      // Kernloch für M3-Blechschraube

led_r   = (ring_aussen + ring_innen) / 4;   // Mitte der LEDs
licht_i = led_r - 3;                         // Lichtring innen
licht_a = led_r + 3;                         // Lichtring außen
R       = ring_aussen / 2 + 8;               // Außenradius
front_x = R - 2.5;                           // vorne (−x) flach abgeschnitten
platte  = 1.2;                               // Wand vor dem Display
oled_x  = front_x - platte;                  // Vorderseite des Moduls (Abstand zur Mitte)
knopf_r = licht_i - 1.5;
flansch = 1.2;                               // Lichtring-Kragen unter dem Rand
flansch_a = licht_a + 1.4;
luft    = 2.5;                               // Abstand LED – Lichtring

z_top     = bd + H;                          // Oberkante Gehäuse
z_led     = z_top - t - flansch - luft;      // Oberkante der LEDs
z_platine = z_led - led_hoehe - ring_dicke;  // Unterkante Ring-Platine

knopf_ueber = 16;                            // so weit steht der Knopf über
knopf_decke = 2.5;
z_knopf_oben = z_top + knopf_ueber;
z_achse_oben = z_knopf_oben - knopf_decke;   // Achse stößt innen an die Decke
turm_platte  = 2;
z_turm       = z_achse_oben - achslaenge + turm_platte;   // Oberkante Turm
bohr_tiefe   = min(11, achslaenge - hals_hoehe - 2);       // so tief steckt die Achse im Knopf
z_nabe       = z_achse_oben - bohr_tiefe;
z_schuerze   = z_top - 3;                    // Knopf taucht 3 mm in die Öffnung ein
turm_a       = 20;

schraub_r = R - 3.6;
schraub_w = [90, 210, 330];
stuetz_w  = [30, 150, 270];
fuss_w    = [60, 180, 300];

z_usb = bd + 1 + 1.2 + 1.6;                 // Mitte der USB-C-Buchse (Platine liegt 1 mm hoch)
esp_x_ende = sqrt(pow(R - w, 2) - pow(esp_b / 2, 2)) - 0.4;

assert(achslaenge >= 15 && achslaenge <= 20, "Achslänge 15–20 mm (längere Achse kürzen)");
assert(z_turm - turm_platte - 6.5 > bd, "Turm zu niedrig für den Drehgeber");
assert(oled_x - oled_dicke >= ring_aussen / 2 + 0.2, "OLED stößt an den LED-Ring");
assert(oled_h + 0.5 < H - t, "Gehäuse zu niedrig für das OLED");
assert(2 * sqrt(R * R - front_x * front_x) > oled_b, "Front zu schmal für das OLED");

$fn = 96;

// alles vor der flachen Front weg
module front_schnitt() {
  translate([-R - 10, -R - 10, -10]) cube([R + 10 - front_x, 2 * R + 20, 200]);
}

// ---------------------------------------------------------------- Boden
module boden() {
  difference() {
    union() {
      // Platte mit gefaster Unterkante
      cylinder(r1 = R - 0.6, r2 = R, h = 0.6);
      translate([0, 0, 0.6]) cylinder(r = R, h = bd - 0.6);
      // Turm für den Drehgeber
      translate([0, 0, bd - 0.01]) difference() {
        translate([-turm_a / 2, -turm_a / 2, 0]) cube([turm_a, turm_a, z_turm - bd]);
        translate([-turm_a / 2 + 2, -turm_a / 2 + 2, -1]) cube([turm_a - 4, turm_a - 4, z_turm - bd - turm_platte + 1]);
        // Fenster für die Kabel
        for (s = [-1, 1]) translate([-5, s * turm_a / 2 - 3, -1]) cube([10, 6, z_turm - bd - turm_platte - 3]);
      }
      // Stützen für den LED-Ring
      for (a = stuetz_w) rotate(a) translate([led_r, 0, bd - 0.01]) cylinder(d = 4, h = z_platine - bd + 0.01, $fn = 24);
      // Halter für den ESP32 (USB-C zeigt nach +x zur Wand)
      translate([esp_x_ende - esp_l, 0, bd - 0.01]) {
        for (s = [-1, 1]) translate([0, s * (esp_b / 2 + spiel) + (s < 0 ? -1.2 : 0), 0]) cube([esp_l - 3, 1.2, 4]);
        translate([-1.2 - spiel, -esp_b / 2 - 1.2, 0]) cube([1.2, esp_b + 2.4, 4]);
        for (x = [1, esp_l - 4], y = [-esp_b / 2 + 0.5, esp_b / 2 - 3.5]) translate([x, y, 0]) cube([3, 3, 1]);
      }
    }
    // Der Drehgeber kommt von unten in den Turm (Gewindehals oben durch, Mutter drauf)
    translate([-turm_a / 2 + 2, -turm_a / 2 + 2, -1]) cube([turm_a - 4, turm_a - 4, bd + 2]);
    // Loch für die Achse
    translate([0, 0, z_turm - turm_platte - 1]) cylinder(d = gewinde_d + 0.4, h = turm_platte + 2, $fn = 48);
    // Schraublöcher mit Senkung
    for (a = schraub_w) rotate(a) translate([schraub_r, 0, 0]) {
      translate([0, 0, -1]) cylinder(d = 3.3, h = bd + 2, $fn = 24);
      translate([0, 0, -0.01]) cylinder(d1 = 6.4, d2 = 3.3, h = 1.55, $fn = 24);
    }
    // Mulden für selbstklebende Gummifüße (Ø 8 mm)
    for (a = fuss_w) rotate(a) translate([R - 9, 0, -0.01]) cylinder(d = 8.6, h = 1, $fn = 32);
    front_schnitt();
  }
}

// ---------------------------------------------------------------- Gehäuse
// Im Ursprung: Unterkante auf dem Boden (z = bd). Profil mit abgerundeter Oberkante.
module gehaeuse_profil() {
  // Wand (innen senkrecht)
  intersection() {
    hull() {
      translate([R - w, 0]) square([w, 0.01]);
      translate([R - 2, H - 2]) circle(r = 2, $fn = 32);
      translate([R - w, H - t]) square([0.01, t]);
    }
    translate([R - w, 0]) square([w, H]);
  }
  // oberer Rand bis zum Lichtring (unten flach)
  intersection() {
    hull() {
      translate([licht_a, H - t]) square([R - 2 - licht_a, t]);
      translate([R - 2, H - 2]) circle(r = 2, $fn = 32);
    }
    translate([licht_a, H - t]) square([R, t]);
  }
}

module gehaeuse() {
  difference() {
    union() {
      rotate_extrude($fn = 128) gehaeuse_profil();
      // Schraubdome
      for (a = schraub_w) rotate(a) translate([schraub_r, 0, 0]) cylinder(r = 3, h = H - 0.5, $fn = 32);
      // Verstärkung hinter der flachen Front (hier sitzt das OLED)
      fb = sqrt(R * R - front_x * front_x);
      translate([-front_x - 0.01, -fb, 0]) cube([front_x - 34.5, 2 * fb, H - t + 0.01]);
    }
    for (a = schraub_w) rotate(a) translate([schraub_r, 0, -1]) cylinder(d = schraube, h = 13, $fn = 24);
    // Öffnung für den USB-C-Stecker (unten offen, Stecker muss mit Knickschutz hinein)
    hull() {
      translate([R - w - 1, -6.25, -1]) cube([w + 2, 12.5, 1]);
      for (s = [-1, 1]) translate([R - w - 1, s * (6.25 - 2), z_usb - bd + 3.5 - 2])
        rotate([0, 90, 0]) cylinder(r = 2, h = w + 2, $fn = 24);
    }
    front_schnitt();
    // Tasche für das OLED-Modul (wird von innen eingesetzt, steht auf dem Boden)
    translate([-oled_x, -oled_b / 2 - spiel, -1]) cube([oled_x, oled_b + 2 * spiel, oled_h + 0.5 + 1]);
    // Sichtfenster, außen angefast
    fz = oled_h / 2 + fenster_versatz;
    hull() {
      translate([-oled_x - 0.01, -fenster_b / 2, fz - fenster_h / 2]) cube([0.02, fenster_b, fenster_h]);
      translate([-front_x - 0.5, -fenster_b / 2 - platte - 0.5, fz - fenster_h / 2 - platte - 0.5])
        cube([0.02, fenster_b + 2 * platte + 1, fenster_h + 2 * platte + 1]);
    }
  }
}

// ---------------------------------------------------------------- Lichtring
module lichtring() {
  difference() {
    union() {
      cylinder(r = flansch_a - spiel, h = flansch, $fn = 128);
      cylinder(r = licht_a - spiel, h = flansch + t, $fn = 128);
    }
    translate([0, 0, -1]) cylinder(r = licht_i + spiel, h = flansch + t + 2, $fn = 128);
  }
}

// ---------------------------------------------------------------- Knopf
// Im Ursprung: Unterkante der Schürze. Gedruckt wird er mit der Oberseite nach unten.
hk = z_knopf_oben - z_schuerze;

module d_bohrung() {
  intersection() {
    circle(d = achse_d + 0.15, $fn = 48);
    translate([-achse_d, -achse_d]) square([achse_d + achse_flach - achse_d / 2 + 0.1, 2 * achse_d]);
  }
}

module knopf() {
  difference() {
    union() {
      difference() {
        rotate_extrude($fn = 128) hull() {
          square([knopf_r, 0.01]);
          translate([knopf_r - 3, hk - 3]) circle(r = 3, $fn = 32);
          square([0.01, hk]);
        }
        translate([0, 0, -1]) cylinder(r = knopf_r - 2, h = hk - knopf_decke + 1);
      }
      // Nabe
      translate([0, 0, z_nabe - z_schuerze]) cylinder(d = 12, h = z_achse_oben - z_nabe + 0.01, $fn = 48);
    }
    // Achsbohrung (D-Form)
    translate([0, 0, z_nabe - z_schuerze - 1]) linear_extrude(bohr_tiefe + 1) d_bohrung();
    // Griffrillen
    for (i = [0 : 35]) rotate(i * 10) translate([knopf_r + 0.35, 0, -1]) cylinder(r = 0.9, h = hk - 3, $fn = 12);
    // leichte Mulde oben
    translate([0, 0, hk + 120 - 0.8]) sphere(r = 120, $fn = 192);
  }
}

// ---------------------------------------------------------------- Vorschau-Hilfen
module led_ring_attrappe() {
  color("#0a5") translate([0, 0, z_platine]) difference() {
    cylinder(d = ring_aussen, h = ring_dicke);
    translate([0, 0, -1]) cylinder(d = ring_innen, h = ring_dicke + 2);
  }
  for (i = [0 : 23]) rotate(i * 15) color("white") translate([led_r - 2.5, -2.5, z_platine + ring_dicke]) cube([5, 5, led_hoehe]);
}

module oled_attrappe() {
  color("#123") translate([-oled_x, -oled_b / 2, bd]) cube([oled_dicke, oled_b, oled_h]);
  color("#000") translate([-oled_x - 0.01, -fenster_b / 2, bd + oled_h / 2 + fenster_versatz - fenster_h / 2])
    cube([0.02, fenster_b, fenster_h]);
}

module ec11_attrappe() {
  color("#888") translate([-6, -6, z_turm - turm_platte - 6.5]) cube([12, 12, 6.5]);
  color("#ccc") translate([0, 0, z_turm - turm_platte]) cylinder(d = gewinde_d, h = hals_hoehe);
  color("#ddd") translate([0, 0, z_turm - turm_platte]) cylinder(d = achse_d, h = achslaenge);
}

// ---------------------------------------------------------------- Auswahl
if (teil == "boden") boden();
else if (teil == "gehaeuse") translate([0, 0, H]) rotate([180, 0, 0]) gehaeuse();   // Oberseite unten
else if (teil == "lichtring") lichtring();
else if (teil == "knopf") translate([0, 0, hk]) rotate([180, 0, 0]) knopf();       // Oberseite unten
else if (teil == "schnitt") {
  difference() {
    union() {
      color("#222") boden();
      color("#333") translate([0, 0, bd]) gehaeuse();
      color("white") translate([0, 0, z_top - t - flansch]) lichtring();
      color("#444") translate([0, 0, z_schuerze]) knopf();
      led_ring_attrappe();
      ec11_attrappe();
      oled_attrappe();
    }
    translate([-100, 0, -1]) cube([200, 100, 100]);
  }
}
else {
  color("#222") boden();
  color("#333", 0.5) translate([0, 0, bd]) gehaeuse();
  color("white") translate([0, 0, z_top - t - flansch]) lichtring();
  color("#444") translate([0, 0, z_schuerze]) knopf();
  led_ring_attrappe();
  ec11_attrappe();
  oled_attrappe();
}

echo(str("Durchmesser ", 2 * R, " mm, Höhe gesamt ", z_knopf_oben, " mm, Knopf Ø ", 2 * knopf_r,
         " mm, Turm bis ", z_turm, " mm, Ring-Platine unten ", z_platine, " mm"));
