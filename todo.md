# TODO

[ ] Parse the mdx files to find the texture used
[ ] Correct the texture path of the models
[ ] Add Doodads &Destructible creation, on the import configuration, change the unit creation panel so it can handle either unit, doodad or destructible creation, the rest of the UI, alteast the labels, should be coherent with this change
        // TODO: Handle Doodads & destructible definition creation and placement on the map
        // Doodads & destructible placement are stored in the DOO DOO.GAME_PATH.getName() archive
        DOO doo;
        new DOO();
        DOO.GAME_PATH.getName();

        // Doodads definition, id always starts with Dxxx
        W3D w3d = mpq.hasFile(W3D.GAME_PATH.getName())
                ? new W3D(new Wc3BinInputStream(new ByteArrayInputStream(mpq.extractFileAsBytes(W3D.GAME_PATH.getName()))))
                : new W3D();

        // Destructible definition, id always start with Bxxx
        W3B w3b = mpq.hasFile(W3B.GAME_PATH.getName())
                ? new W3B(new Wc3BinInputStream(new ByteArrayInputStream(mpq.extractFileAsBytes(W3B.GAME_PATH.getName()))))
                : new W3B();

[ ] Precise what the tool does the MPQ file archive in the Help section & readme "usage", reassure the user that it won't destroys its data, advise
[ ] Precise game version is expected to work (last one on battlenet)
[ ] Upon processing the map, if the target output file already exist, display a confirm pop up to warn the user

[ ] Add an option "None" to not rename the unit with a formatter

[ ] Check if I precised that it doesn't creates an unit for portrait
